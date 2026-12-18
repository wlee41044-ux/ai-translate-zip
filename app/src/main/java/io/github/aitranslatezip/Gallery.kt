package io.github.aitranslatezip

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import io.github.aitranslatezip.core.AiZip

/** 갤러리(사진 앱) 앨범 = MediaStore 의 폴더(버킷) */
object Gallery {
    data class Album(val id: Long, val name: String, val count: Int, val cover: Uri, val latest: Long)

    fun albums(ctx: Context): List<Album> {
        val map = linkedMapOf<Long, Album>()
        ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME, MediaStore.Images.Media.DATE_MODIFIED),
            null, null, "${MediaStore.Images.Media.DATE_MODIFIED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val bucket = c.getLong(1)
                val a = map[bucket]
                if (a == null) map[bucket] = Album(bucket, c.getString(2) ?: "이름 없음", 1, ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getLong(3))
                else map[bucket] = a.copy(count = a.count + 1)
            }
        }
        return map.values.toList() // 최근에 바뀐 앨범부터
    }

    /** 앨범의 사진들: 파일 이름 순 (만화 쪽 순서) */
    fun photos(ctx: Context, albumId: Long): List<Uri> {
        val out = mutableListOf<Pair<String, Uri>>()
        ctx.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
            "${MediaStore.Images.Media.BUCKET_ID} = ?", arrayOf(albumId.toString()), null,
        )?.use { c ->
            while (c.moveToNext()) out += (c.getString(1) ?: "") to ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
        }
        return out.sortedWith { a, b -> AiZip.natural.compare(a.first, b.first) }.map { it.second }
    }

    fun thumb(ctx: Context, uri: Uri): Bitmap? = runCatching { ctx.contentResolver.loadThumbnail(uri, Size(240, 240), null) }.getOrNull()
}
