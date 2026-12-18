package io.github.aitranslatezip

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 번역된 책 내보내기: 갤러리 / ZIP. 번역본이 없는 쪽은 원본으로 채움 */
object Saver {
    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), " ").trim().take(60).ifEmpty { "book" }

    private fun mime(ext: String) = when (ext.lowercase()) {
        "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "bmp" -> "image/bmp"; else -> "image/jpeg"
    }

    /** 쪽 번호 순서대로 (번역본 우선) */
    fun finalPages(ctx: Context, b: Book): List<Pair<String, File>> {
        val ko = Library.translated(ctx, b)
        return (1..b.pages.size).map { no ->
            val f = ko[no] ?: Library.page(ctx, b, no)
            AiZip.pageName(no, "x." + (Library.imageExt(f) ?: f.extension.ifEmpty { "jpg" })) to f
        }
    }

    /** 사진 앱의 "Pictures/AI번역/<제목>" 앨범에 → 저장한 장 수 */
    suspend fun toGallery(ctx: Context, b: Book, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        val pages = finalPages(ctx, b)
        var n = 0
        for ((i, p) in pages.withIndex()) {
            onProgress(i, pages.size)
            val (name, f) = p
            val ext = name.substringAfterLast('.')
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${safe(b.title).take(40)}_$name")
                put(MediaStore.Images.Media.MIME_TYPE, mime(ext))
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AI번역/${safe(b.title)}")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: continue
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                n++
            } catch (e: Exception) {
                ctx.contentResolver.delete(uri, null, null)
            }
        }
        n
    }

    fun zipName(b: Book) = "${safe(b.title)}_번역본.zip"

    /** 번역본 ZIP (cacheDir/share) */
    suspend fun buildZip(ctx: Context, b: Book): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val zip = File(dir, zipName(b))
        ZipOutputStream(zip.outputStream().buffered()).use { zo ->
            for ((name, f) in finalPages(ctx, b)) {
                zo.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zo) }
                zo.closeEntry()
            }
        }
        zip
    }

    suspend fun copyTo(ctx: Context, f: File, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } != null }.getOrDefault(false)
    }
}
