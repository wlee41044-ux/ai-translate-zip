package io.github.aitranslatezip

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/**
 * 책 = 한 번에 넣은 사진들. filesDir/books/<id>/
 *   book.json  제목·번역 코드·쪽 파일 이름(순서대로)
 *   pages/     원본 쪽 (p001.jpg …)
 *   ko/        돌려받은 번역본 (쪽 번호.확장자)
 *   out/       만든 ZIP 또는 시트 + info.json (다시 만들거나 지울 때까지 남음)
 *   sheets.json  시트 칸 자리 (돌아온 시트 자르기용)
 */
data class Book(val id: Long, val title: String, val code: Int, val pages: List<String>, val created: Long)

object Library {
    val books = MutableStateFlow<List<Book>>(emptyList())
    /** 번역본·만든 파일이 바뀌면 올림 (화면 새로 그리기) */
    val version = MutableStateFlow(0)

    fun root(ctx: Context) = File(ctx.filesDir, "books")
    fun dir(ctx: Context, id: Long) = File(root(ctx), id.toString())
    fun pagesDir(ctx: Context, id: Long) = File(dir(ctx, id), "pages")
    fun koDir(ctx: Context, id: Long) = File(dir(ctx, id), "ko")
    fun outDir(ctx: Context, id: Long) = File(dir(ctx, id), "out")

    fun page(ctx: Context, b: Book, no: Int): File = File(pagesDir(ctx, b.id), b.pages[no - 1])

    private fun read(dir: File): Book? = runCatching {
        val o = JSONObject(File(dir, "book.json").readText())
        val a = o.getJSONArray("pages")
        Book(dir.name.toLong(), o.getString("title"), o.getInt("code"), (0 until a.length()).map { a.getString(it) }, o.optLong("created"))
    }.getOrNull()

    private fun write(ctx: Context, b: Book) {
        File(dir(ctx, b.id), "book.json").writeText(
            JSONObject().put("title", b.title).put("code", b.code).put("created", b.created).put("pages", JSONArray(b.pages)).toString(),
        )
    }

    fun load(ctx: Context) {
        books.value = root(ctx).listFiles()?.mapNotNull { if (it.name.toLongOrNull() != null) read(it) else null }.orEmpty().sortedByDescending { it.created }
    }

    fun get(id: Long) = books.value.firstOrNull { it.id == id }
    fun byCode(code: Int) = books.value.firstOrNull { it.code == code }

    fun rename(ctx: Context, b: Book, title: String) {
        write(ctx, b.copy(title = title.trim().ifEmpty { b.title }))
        load(ctx)
    }

    fun delete(ctx: Context, b: Book) {
        dir(ctx, b.id).deleteRecursively()
        load(ctx)
    }

    /** 번역 코드: 넣은 순서대로 1, 2, 3 … (지운 책 번호는 다시 안 씀) */
    private fun nextCode(ctx: Context): Int {
        val f = File(ctx.filesDir, "next-code.txt")
        val n = f.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: 1
        f.writeText((n + 1).toString())
        return n
    }

    fun displayName(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    fun isZip(ctx: Context, uri: Uri): Boolean {
        val head = runCatching { ctx.contentResolver.openInputStream(uri)?.use { s -> ByteArray(4).also { s.read(it) } } }.getOrNull() ?: return false
        return head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
    }

    /** 고른 것들(사진 여러 장, ZIP 섞여도 됨)의 기본 제목 */
    fun suggestTitle(ctx: Context, uris: List<Uri>): String {
        val names = uris.map { displayName(ctx, it) }
        names.firstOrNull { it.endsWith(".zip", true) }?.let { return it.substringBeforeLast('.') }
        return "책 " + java.text.SimpleDateFormat("M월 d일 HH:mm", java.util.Locale.KOREA).format(java.util.Date())
    }

    /**
     * 사진·ZIP 들로 새 책. 쪽 순서: 고른 순서가 아니라 파일 이름 순(2 가 10 보다 앞). ZIP 안 사진도 이름 순.
     * [onProgress] (지금, 전체)
     */
    suspend fun create(ctx: Context, uris: List<Uri>, title: String, onProgress: (Int, Int) -> Unit = { _, _ -> }): Book = withContext(Dispatchers.IO) {
        val id = System.currentTimeMillis()
        val tmp = File(root(ctx), ".new-$id").apply { deleteRecursively(); mkdirs() }
        try {
            // 1) 모두 임시 폴더로 (이름 → 파일)
            val items = mutableListOf<Pair<String, File>>()
            var n = 0
            for ((i, uri) in uris.withIndex()) {
                onProgress(i, uris.size)
                val name = displayName(ctx, uri)
                if (isZip(ctx, uri)) {
                    unzipImages(ctx, uri, name.substringBeforeLast('.'), tmp) { entry, f -> items += entry to f }
                } else {
                    val f = File(tmp, "in${n++}")
                    ctx.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: continue
                    if (isImageFile(f)) items += name to f else f.delete()
                }
            }
            if (items.isEmpty()) throw IOException("사진이 없어요")
            // 2) 이름 순으로 p001… 로
            val sorted = items.sortedWith { a, b -> AiZip.natural.compare(a.first, b.first) }
            val pages = File(tmp, "pages").apply { mkdirs() }
            val names = sorted.mapIndexed { i, (name, f) ->
                val ext = imageExt(f) ?: name.substringAfterLast('.', "jpg").lowercase()
                val pn = AiZip.pageName(i + 1, "x.$ext")
                if (!f.renameTo(File(pages, pn))) { f.copyTo(File(pages, pn), overwrite = true); f.delete() }
                pn
            }
            tmp.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            val book = Book(id, title.trim().ifEmpty { "제목 없음" }, nextCode(ctx), names, System.currentTimeMillis())
            val dest = dir(ctx, id)
            if (!tmp.renameTo(dest)) { tmp.copyRecursively(dest, overwrite = true); tmp.deleteRecursively() }
            write(ctx, book)
            load(ctx)
            book
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** ZIP 안의 그림만 꺼냄 (윈도우에서 만든 한글 이름 ZIP 도: UTF-8 이 안 되면 CP949 로 다시) */
    fun unzipImages(ctx: Context, uri: Uri, prefix: String, dir: File, onImage: (String, File) -> Unit) {
        val got = mutableListOf<Pair<String, File>>()
        fun run(cs: Charset) {
            got.forEach { it.second.delete() }; got.clear()
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("파일을 열 수 없어요")
            var total = 0L
            ZipInputStream(input.buffered(), cs).use { zin ->
                var k = 0
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (e.isDirectory) continue
                    val base = e.name.substringAfterLast('/').substringAfterLast('\\')
                    if (base.startsWith(".") || e.name.startsWith("__MACOSX") || !AiZip.isImage(base)) continue
                    if (++k > 3000) throw IOException("파일이 너무 많아요")
                    val f = File(dir, "z${System.nanoTime()}_$k")
                    f.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = zin.read(buf); if (r < 0) break
                            total += r
                            if (total > 3L * 1024 * 1024 * 1024) throw IOException("ZIP 이 너무 커요")
                            out.write(buf, 0, r)
                        }
                    }
                    got += "$prefix/${e.name}" to f
                }
            }
        }
        try { run(Charsets.UTF_8) } catch (e: IllegalArgumentException) { run(Charset.forName("MS949")) }
        got.forEach { onImage(it.first, it.second) }
    }

    fun isImageFile(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    /** 파일 머리로 그림 형식 (jpg/png/webp/gif/bmp), 모르면 null */
    fun imageExt(f: File): String? {
        val h = runCatching { f.inputStream().use { s -> ByteArray(12).also { s.read(it) } } }.getOrNull() ?: return null
        fun b(i: Int) = h[i].toInt() and 0xff
        return when {
            b(0) == 0xFF && b(1) == 0xD8 -> "jpg"
            b(0) == 0x89 && h[1] == 'P'.code.toByte() -> "png"
            h[0] == 'G'.code.toByte() && h[1] == 'I'.code.toByte() -> "gif"
            h[0] == 'R'.code.toByte() && h[8] == 'W'.code.toByte() -> "webp"
            h[0] == 'B'.code.toByte() && h[1] == 'M'.code.toByte() -> "bmp"
            else -> null
        }
    }

    // ---- 번역본 ----

    /** 쪽 번호 → 번역본 파일 */
    fun translated(ctx: Context, b: Book): Map<Int, File> =
        koDir(ctx, b.id).listFiles()?.mapNotNull { f -> f.nameWithoutExtension.toIntOrNull()?.takeIf { it in 1..b.pages.size }?.let { it to f } }?.toMap().orEmpty()

    /** 번역본 한 쪽 넣기 (예전 것은 바꿈) */
    fun putTranslation(ctx: Context, b: Book, no: Int, src: File) {
        val dir = koDir(ctx, b.id).apply { mkdirs() }
        dir.listFiles()?.filter { it.nameWithoutExtension == no.toString() }?.forEach { it.delete() }
        val ext = imageExt(src) ?: "jpg"
        src.copyTo(File(dir, "$no.$ext"), overwrite = true)
    }

    fun clearTranslations(ctx: Context, b: Book) {
        koDir(ctx, b.id).deleteRecursively()
        version.value++
    }

    // ---- 지시서 (설정에서 고친 것) ----

    private fun promptFile(ctx: Context) = File(ctx.filesDir, "prompt.txt")
    fun promptBody(ctx: Context): String = promptFile(ctx).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() } ?: AiZip.PROMPT_BODY
    fun isCustomPrompt(ctx: Context) = promptFile(ctx).isFile
    fun setPromptBody(ctx: Context, text: String?) {
        if (text == null || text.trim() == AiZip.PROMPT_BODY.trim()) promptFile(ctx).delete() else promptFile(ctx).writeText(text)
    }
}
