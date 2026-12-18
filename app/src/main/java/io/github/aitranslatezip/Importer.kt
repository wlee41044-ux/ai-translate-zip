package io.github.aitranslatezip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import io.github.aitranslatezip.core.AiSheet
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

/**
 * 돌려받은 번역본 넣기: ZIP(쪽 이름 p001… 으로 맞춤) 또는 이미지 시트(지문으로 어느 시트인지 찾아 칸대로 자름).
 * 어느 책인지: manifest → 이름의 번역 코드(N[AITZ]) → 제목. 모르면 사람이 고름.
 */
object Importer {
    /** 어느 책인지 몰라 물어볼 ZIP: 꺼낸 쪽들 */
    data class Pending(val name: String, val pages: List<Pair<Int, File>>)

    data class Result(val messages: List<String>, val pending: List<Pending>)

    private fun work(ctx: Context) = File(ctx.cacheDir, "import").apply { mkdirs() }

    suspend fun import(ctx: Context, uris: List<Uri>): Result = withContext(Dispatchers.IO) {
        val msgs = mutableListOf<String>()
        val pending = mutableListOf<Pending>()
        val images = mutableListOf<Pair<File, String>>()
        val dir = File(work(ctx), System.nanoTime().toString()).apply { mkdirs() }
        for (uri in uris) {
            val name = Library.displayName(ctx, uri)
            try {
                if (Library.isZip(ctx, uri)) {
                    val r = readZip(ctx, uri, name, dir)
                    if (r is String) msgs += r else pending += r as Pending
                } else {
                    val f = File(dir, "img${images.size}")
                    ctx.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                    if (f.length() > 0 && Library.isImageFile(f)) images += f to name
                }
            } catch (e: Exception) {
                msgs += "「$name」 읽지 못했어요: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        if (images.isNotEmpty()) msgs += sheets(ctx, images, dir)
        if (pending.isEmpty()) dir.deleteRecursively()
        Library.version.value++
        Result(msgs, pending)
    }

    /** 적용했으면 결과 문구, 어느 책인지 모르면 Pending */
    private fun readZip(ctx: Context, uri: Uri, zipName: String, dir: File): Any {
        var manifest: AiZip.Manifest? = null
        var manifestApp: String? = null
        val incoming = mutableListOf<Triple<Int, File, Long>>()
        val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("파일을 열 수 없어요")
        ZipInputStream(input.buffered()).use { zin ->
            var n = 0
            var total = 0L
            while (true) {
                val e = try { zin.nextEntry } catch (x: IllegalArgumentException) { throw IOException("ZIP 안 파일 이름을 못 읽어요") } ?: break
                if (e.isDirectory) continue
                val base = e.name.substringAfterLast('/').substringAfterLast('\\')
                if (base.startsWith(".") || e.name.startsWith("__MACOSX")) continue
                if (++n > 3000) throw IOException("파일이 너무 많아요")
                when {
                    base.equals(AiZip.MANIFEST, true) -> {
                        val t = zin.readBytes().decodeToString()
                        manifest = AiZip.parseManifest(t)
                        manifestApp = runCatching { org.json.JSONObject(t).optString("app") }.getOrNull()
                    }
                    AiZip.isImage(base) -> {
                        val no = AiZip.pageNo(base) ?: continue
                        val f = File(dir, "z${n}_$no")
                        val crc = CRC32()
                        f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val r = zin.read(buf); if (r < 0) break
                                total += r
                                if (total > 3L * 1024 * 1024 * 1024) throw IOException("ZIP 이 너무 커요")
                                crc.update(buf, 0, r); out.write(buf, 0, r)
                            }
                        }
                        incoming += Triple(no, f, crc.value)
                    }
                }
            }
        }
        if (incoming.isEmpty()) throw IOException("쪽 그림(p001.jpg 같은 이름)이 없어요")
        val m = manifest
        // 같은 쪽이 여러 개면 나중 것, 원본 그대로인 쪽(번역 안 됨)은 뺌
        val dedup = incoming.groupBy { it.first }.map { it.value.last() }
        val kept = if (m != null && m.crcs.isNotEmpty()) dedup.filter { m.crcs[it.first] != it.third } else dedup
        val unchanged = dedup.size - kept.size
        val book = m?.takeIf { manifestApp == "ai-translate-zip" }?.let { Library.get(it.archiveId) }
            ?: AiZip.codeOf(zipName)?.let { Library.byCode(it) }
            ?: byTitle(AiZip.titleOf(zipName).ifBlank { m?.title.orEmpty() })
        val pages = kept.map { it.first to it.second }
        if (book == null) {
            if (pages.isEmpty()) return "「$zipName」 번역된 쪽이 없어요 (원본 그대로)"
            return Pending(zipName, pages)
        }
        val n = apply(ctx, book, pages)
        return "「${book.title.take(30)}」 번역본 ${n}쪽 넣었어요" + (if (unchanged > 0) " (번역 안 된 ${unchanged}쪽 뺌)" else "")
    }

    private fun byTitle(title: String): Book? {
        if (title.isBlank()) return null
        fun norm(s: String) = s.replace(Regex("""[\\/:*?"<>|\s_]"""), "").lowercase()
        val t = norm(title).take(40)
        return Library.books.value.filter { norm(it.title).take(40) == t }.singleOrNull()
    }

    /** 쪽들을 책에 넣음 → 넣은 쪽 수 */
    fun apply(ctx: Context, book: Book, pages: List<Pair<Int, File>>): Int {
        var n = 0
        for ((no, f) in pages) {
            if (no !in 1..book.pages.size || !Library.isImageFile(f)) continue
            Library.putTranslation(ctx, book, no, f)
            n++
        }
        Library.version.value++
        return n
    }

    fun discard(ctx: Context) = work(ctx).deleteRecursively()

    /** 시트 그림들: 지문으로 시트를 찾아 칸대로 잘라 넣음 */
    private fun sheets(ctx: Context, files: List<Pair<File, String>>, dir: File): List<String> {
        val all = Sheets.layouts(ctx).flatMap { l -> l.sheets.map { l to it } }
        if (all.isEmpty()) return listOf("그림 ${files.size}장: 이 앱에서 만든 이미지 시트가 없어서 어디에 넣을지 몰라요")
        val out = mutableListOf<String>()
        var unchanged = 0
        val infos = files.mapNotNull { (f, name) ->
            val c = Sheets.crc(f)
            if (all.any { it.second.crc == c }) { unchanged++; return@mapNotNull null }
            Sheets.fingerprintOf(f)?.let { Triple(f, name, it) }
        }
        val raw = infos.map { (_, name, fp) ->
            val code = AiZip.codeOf(name)
            val sheetNo = Regex("""시트\s*(\d+)""").find(name)?.groupValues?.get(1)?.toIntOrNull()
            DoubleArray(all.size) { j ->
                val (l, s) = all[j]
                var v = AiSheet.similarity(fp.first, s.fp, fp.second.toDouble() / fp.third, s.width.toDouble() / s.height)
                if (code != null && Library.get(l.archiveId)?.code == code && sheetNo == s.index + 1) v += 0.3
                v
            }
        }
        val pairs = AiSheet.assign(raw.map { row -> DoubleArray(row.size) { if (row[it] >= AiSheet.MATCH) row[it] else -1.0 } }).toMutableMap()
        // 덜 닮은 그림: 맞춘 책(또는 시트를 만든 책이 하나뿐이면 그 책)의 남은 시트 중 가장 닮은 것에
        val books = pairs.values.map { all[it].first.archiveId }.toSet().ifEmpty { all.map { it.first.archiveId }.toSet().takeIf { it.size == 1 }.orEmpty() }
        infos.indices.filter { it !in pairs }
            .flatMap { i -> all.indices.filter { j -> all[j].first.archiveId in books && j !in pairs.values }.map { j -> Triple(i, j, raw[i][j]) } }
            .filter { it.third > 0.2 }.sortedByDescending { it.third }
            .forEach { (i, j, _) -> if (i !in pairs && j !in pairs.values) pairs[i] = j }

        val byBook = linkedMapOf<Long, MutableList<Pair<Int, File>>>()
        for ((i, j) in pairs) {
            val (f, _, fp) = infos[i]
            val (l, s) = all[j]
            val list = byBook.getOrPut(l.archiveId) { mutableListOf() }
            val decoder = runCatching { BitmapRegionDecoder.newInstance(f.path, false) }.getOrNull()
            val whole = if (decoder == null) runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() else null
            if (decoder == null && whole == null) continue
            try {
                for (c in s.cells) {
                    val r = AiSheet.scaled(c, s.width, s.height, fp.second, fp.third)
                    val bmp = runCatching {
                        if (decoder != null) decoder.decodeRegion(Rect(r[0], r[1], r[0] + r[2], r[1] + r[3]), null)
                        else {
                            val x = r[0].coerceAtMost(whole!!.width - 1); val y = r[1].coerceAtMost(whole.height - 1)
                            Bitmap.createBitmap(whole, x, y, r[2].coerceAtMost(whole.width - x), r[3].coerceAtMost(whole.height - y))
                        }
                    }.getOrNull() ?: continue
                    val cell = File(dir, "${l.archiveId}_${c.pageNo}.jpg")
                    cell.outputStream().buffered().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    bmp.recycle()
                    list += c.pageNo to cell
                }
            } finally {
                decoder?.recycle(); whole?.recycle()
            }
        }
        for ((id, pages) in byBook) {
            val b = Library.get(id) ?: continue
            val l = all.first { it.first.archiveId == id }.first
            val got = pairs.values.count { all[it].first.archiveId == id }
            out += "「${b.title.take(30)}」 시트 ${got}장에서 번역본 ${apply(ctx, b, pages)}쪽 넣었어요" +
                if (got < l.sheets.size) " (시트 ${l.sheets.size}장 중 ${got}장만 받음)" else ""
        }
        val unknown = infos.size - pairs.size
        if (unknown > 0) out += "어느 시트인지 모르는 그림 ${unknown}장"
        if (unchanged > 0) out += "번역 안 된 원본 시트 ${unchanged}장은 뺐어요"
        return out
    }
}
