package io.github.aitranslatezip

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 고른 사진(ZIP 섞여도 됨)을 쪽 순서대로 담고 번역 지시서를 넣은 ZIP 하나 만들기 */
object Zipper {
    data class Made(val zip: File, val pages: Int)

    private fun name(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    private fun isZip(ctx: Context, uri: Uri): Boolean {
        val h = runCatching { ctx.contentResolver.openInputStream(uri)?.use { s -> ByteArray(2).also { s.read(it) } } }.getOrNull() ?: return false
        return h[0] == 'P'.code.toByte() && h[1] == 'K'.code.toByte()
    }

    private fun isImage(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    /** 파일 머리로 형식 */
    private fun ext(f: File, fallback: String): String {
        val h = runCatching { f.inputStream().use { s -> ByteArray(12).also { s.read(it) } } }.getOrNull() ?: return fallback
        fun b(i: Int) = h[i].toInt() and 0xff
        return when {
            b(0) == 0xFF && b(1) == 0xD8 -> "jpg"
            b(0) == 0x89 && h[1] == 'P'.code.toByte() -> "png"
            h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte() -> "gif"
            h[0] == 'R'.code.toByte() && h[8] == 'W'.code.toByte() -> "webp"
            else -> fallback
        }
    }

    /** 번역 코드: 만든 순서대로 1, 2, 3 … */
    private fun nextCode(ctx: Context): Int {
        val f = File(ctx.filesDir, "next-code.txt")
        val n = f.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: 1
        f.writeText((n + 1).toString())
        return n
    }

    /** ZIP 안의 그림만 꺼냄 (UTF-8 이름이 안 되면 CP949 로 다시) */
    private fun unzip(ctx: Context, uri: Uri, prefix: String, dir: File): List<Pair<String, File>> {
        fun run(cs: Charset): List<Pair<String, File>> {
            val got = mutableListOf<Pair<String, File>>()
            try {
                val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("파일을 열 수 없어요")
                ZipInputStream(input.buffered(), cs).use { zin ->
                    var k = 0
                    while (true) {
                        val e = zin.nextEntry ?: break
                        if (e.isDirectory) continue
                        val base = e.name.substringAfterLast('/').substringAfterLast('\\')
                        if (base.startsWith(".") || e.name.startsWith("__MACOSX") || !AiZip.isImage(base)) continue
                        if (++k > 3000) throw IOException("파일이 너무 많아요")
                        val f = File(dir, "z${System.nanoTime()}_$k")
                        f.outputStream().use { zin.copyTo(it) }
                        got += "$prefix/${e.name}" to f
                    }
                }
                return got
            } catch (e: Exception) {
                got.forEach { it.second.delete() }
                throw e
            }
        }
        return try { run(Charsets.UTF_8) } catch (e: IllegalArgumentException) { run(Charset.forName("MS949")) }
    }

    /** [title] 정해 두면 그걸로 (앨범 이름), [keepOrder] 면 고른 순서 그대로 (아니면 파일 이름 순) */
    suspend fun make(ctx: Context, uris: List<Uri>, title: String? = null, keepOrder: Boolean = false, onProgress: (String) -> Unit): Made = withContext(Dispatchers.IO) {
        val work = File(ctx.cacheDir, "work").apply { deleteRecursively(); mkdirs() }
        val outDir = File(ctx.cacheDir, "out").apply { deleteRecursively(); mkdirs() }
        try {
            val items = mutableListOf<Pair<String, File>>()
            var zipTitle: String? = null
            for ((i, uri) in uris.withIndex()) {
                onProgress("사진 읽는 중… (${i + 1}/${uris.size})")
                val n = name(ctx, uri)
                if (isZip(ctx, uri)) {
                    if (zipTitle == null) zipTitle = n.substringBeforeLast('.')
                    items += unzip(ctx, uri, n.substringBeforeLast('.'), work)
                } else {
                    val f = File(work, "in$i")
                    ctx.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: continue
                    if (isImage(f)) items += n to f else f.delete()
                }
            }
            if (items.isEmpty()) throw IOException("사진이 없어요")
            // 쪽 순서 = 파일 이름 순 (2 가 10 보다 앞)
            val sorted = if (keepOrder) items else items.sortedWith { a, b -> AiZip.natural.compare(a.first, b.first) }
            val code = nextCode(ctx)
            val t = title?.takeIf { it.isNotBlank() } ?: zipTitle ?: ("만화 " + java.text.SimpleDateFormat("M월 d일 HH시mm분", java.util.Locale.KOREA).format(java.util.Date()))
            val zip = File(outDir, AiZip.zipName(t, 1, 1, code))
            val names = linkedMapOf<String, Long>()
            val crcs = linkedMapOf<String, Long>()
            ZipOutputStream(zip.outputStream().buffered()).use { zo ->
                zo.putNextEntry(ZipEntry(AiZip.PROMPT_FILE))
                zo.write(AiZip.prompt(t, sorted.size, 1, sorted.size, 1, 1, code).toByteArray())
                zo.closeEntry()
                for ((i, p) in sorted.withIndex()) {
                    onProgress("ZIP 만드는 중… (${i + 1}/${sorted.size})")
                    val f = p.second
                    val pn = AiZip.pageName(i + 1, "x." + ext(f, p.first.substringAfterLast('.', "jpg").lowercase()))
                    names[pn] = (i + 1).toLong()
                    zo.putNextEntry(ZipEntry(pn))
                    val crc = CRC32()
                    f.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val r = input.read(buf); if (r < 0) break; crc.update(buf, 0, r); zo.write(buf, 0, r) }
                    }
                    crcs[pn] = crc.value
                    zo.closeEntry()
                    f.delete()
                }
                zo.putNextEntry(ZipEntry(AiZip.MANIFEST))
                zo.write(AiZip.manifest(code.toLong(), t, names, crcs).toByteArray())
                zo.closeEntry()
            }
            Made(zip, sorted.size)
        } finally {
            work.deleteRecursively()
        }
    }
}
