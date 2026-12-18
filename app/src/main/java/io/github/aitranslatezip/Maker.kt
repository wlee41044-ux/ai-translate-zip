package io.github.aitranslatezip

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import io.github.aitranslatezip.core.AiSheet
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 한 번에 AI 앱에 보낼 것: ZIP 하나, 또는 시트 그림 여러 장 + 지시문 */
data class SendSet(val label: String, val files: List<File>, val prompt: String)

/** 책 하나로 만든 것 (out/info.json) */
data class Made(val sheet: Boolean, val time: Long, val sets: List<SendSet>)

/** 번역용 ZIP·이미지 시트 만들기 (화면을 나가도 계속) */
object Maker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    data class Progress(val bookId: Long, val done: Int, val total: Int, val message: String, val error: String? = null, val finished: Boolean = false)
    val progress = MutableStateFlow<Progress?>(null)

    fun made(ctx: Context, id: Long): Made? = runCatching {
        val dir = Library.outDir(ctx, id)
        val o = JSONObject(File(dir, "info.json").readText())
        val sa = o.getJSONArray("sets")
        Made(o.optBoolean("sheet"), o.optLong("time"), (0 until sa.length()).map { i ->
            val s = sa.getJSONObject(i)
            val fa = s.getJSONArray("files")
            SendSet(s.optString("label"), (0 until fa.length()).map { File(dir, fa.getString(it)) }.filter { it.isFile }, s.optString("prompt"))
        }.filter { it.files.isNotEmpty() })
    }.getOrNull()?.takeIf { it.sets.isNotEmpty() }

    fun deleteMade(ctx: Context, id: Long) {
        Library.outDir(ctx, id).deleteRecursively()
        Library.version.value++
    }

    private fun save(ctx: Context, b: Book, tmp: File, sheet: Boolean, sets: List<SendSet>) {
        val o = JSONObject().put("sheet", sheet).put("time", System.currentTimeMillis()).put("sets", JSONArray(sets.map { s ->
            JSONObject().put("label", s.label).put("prompt", s.prompt).put("files", JSONArray(s.files.map { it.name }))
        }))
        File(tmp, "info.json").writeText(o.toString())
        val out = Library.outDir(ctx, b.id)
        out.deleteRecursively()
        if (!tmp.renameTo(out)) { tmp.copyRecursively(out, overwrite = true); tmp.deleteRecursively() }
        Library.version.value++
    }

    fun cancel() {
        job?.cancel()
        progress.value = null
    }

    /** [chunk] 쪽씩 나눈 ZIP 들 (0 = 하나로). 안에 쪽 그림 p001… + 지시서 + manifest */
    fun startZip(ctx: Context, b: Book, chunk: Int) = run(ctx, b) { tmp ->
        val body = Library.promptBody(ctx)
        val ranges = AiZip.chunks(b.pages.size, chunk)
        val sets = mutableListOf<SendSet>()
        for ((pi, range) in ranges.withIndex()) {
            val zip = File(tmp, AiZip.zipName(b.title, pi + 1, ranges.size, b.code))
            val names = linkedMapOf<String, Long>()
            val crcs = linkedMapOf<String, Long>()
            val prompt = AiZip.prompt(b.title, range.count(), range.first + 1, range.last + 1, pi + 1, ranges.size, b.code, body)
            ZipOutputStream(zip.outputStream().buffered()).use { zo ->
                zo.putNextEntry(ZipEntry(AiZip.PROMPT_FILE))
                zo.write(prompt.toByteArray())
                zo.closeEntry()
                for (i in range) {
                    progress.value = Progress(b.id, i, b.pages.size, "${i + 1}쪽 넣는 중")
                    val name = b.pages[i]
                    names[name] = (i + 1).toLong()
                    zo.putNextEntry(ZipEntry(name))
                    val crc = CRC32()
                    Library.page(ctx, b, i + 1).inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val r = input.read(buf); if (r < 0) break; crc.update(buf, 0, r); zo.write(buf, 0, r) }
                    }
                    crcs[name] = crc.value
                    zo.closeEntry()
                }
                zo.putNextEntry(ZipEntry(AiZip.MANIFEST))
                zo.write(AiZip.manifest(b.id, b.title, names, crcs).toByteArray())
                zo.closeEntry()
            }
            val label = if (ranges.size > 1) "${pi + 1}/${ranges.size} · ${range.first + 1}~${range.last + 1}쪽" else "${b.pages.size}쪽"
            sets += SendSet(label, listOf(zip), "안에 든 지시서(${AiZip.PROMPT_FILE})대로 해 줘.\n\n$prompt")
        }
        save(ctx, b, tmp, sheet = false, sets = sets)
    }

    /** 이미지 시트: 쪽들을 격자로 붙인 큰 그림들. 칸 자리는 sheets.json 에 기억 */
    fun startSheets(ctx: Context, b: Book) = run(ctx, b) { tmp ->
        val body = Library.promptBody(ctx)
        val plan = AiSheet.plan(b.pages.size)
        val sheets = mutableListOf<AiSheet.Sheet>()
        val sets = mutableListOf<SendSet>()
        for ((gi, group) in plan.withIndex()) {
            val files = mutableListOf<File>()
            for ((si, range) in group.withIndex()) {
                progress.value = Progress(b.id, range.first, b.pages.size, "시트 ${si + 1}/${group.size} 붙이는 중")
                val file = File(tmp, AiSheet.fileName(b.title, b.code, gi, plan.size, si, group.size))
                sheets += Sheets.compose(range.map { Library.page(ctx, b, it + 1) }, range.first, gi, si, group.size, file)
                files += file
            }
            val prompt = AiSheet.prompt(b.title, b.code, group.size, group.sumOf { it.count() }, group.first().first + 1, group.last().last + 1, gi, plan.size, body)
            sets += SendSet("시트 ${files.size}장", files, prompt)
        }
        Sheets.saveLayout(ctx, AiSheet.Layout(b.id, b.title, sheets))
        save(ctx, b, tmp, sheet = true, sets = sets)
    }

    private fun run(ctx: Context, b: Book, work: suspend (File) -> Unit) {
        job?.cancel()
        progress.value = Progress(b.id, 0, b.pages.size, "준비 중…")
        job = scope.launch {
            val tmp = File(Library.dir(ctx, b.id), ".out-tmp").apply { deleteRecursively(); mkdirs() }
            try {
                work(tmp)
                progress.value = Progress(b.id, b.pages.size, b.pages.size, "다 만들었어요", finished = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val why = if (e is OutOfMemoryError) "메모리가 모자라요" else e.message ?: e.javaClass.simpleName
                progress.value = Progress(b.id, 0, b.pages.size, "못 만들었어요", error = why, finished = true)
            } finally {
                tmp.deleteRecursively()
            }
        }
    }
}

/** 시트 붙이기·자르기 */
object Sheets {
    private const val GUTTER = 0xFF808080.toInt()

    private fun layoutFile(ctx: Context, id: Long) = File(Library.dir(ctx, id), "sheets.json")
    fun saveLayout(ctx: Context, l: AiSheet.Layout) = layoutFile(ctx, l.archiveId).writeText(AiSheet.encode(l))
    fun layouts(ctx: Context): List<AiSheet.Layout> =
        Library.books.value.mapNotNull { b -> layoutFile(ctx, b.id).takeIf { it.isFile }?.let { runCatching { AiSheet.decode(it.readText()) }.getOrNull() } }

    /** 쪽들을 한 장에 붙여 [out] 에 저장 (메모리가 모자라면 더 작게) */
    fun compose(pages: List<File>, firstIndex: Int, group: Int, index: Int, count: Int, out: File): AiSheet.Sheet {
        val sizes = pages.map { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            o.outWidth to o.outHeight
        }
        val ok = sizes.filter { it.first > 0 && it.second > 0 }
        if (ok.isEmpty()) throw IOException("그림을 읽지 못했어요")
        val aspect = ok.map { it.first.toDouble() / it.second }.sorted()[ok.size / 2]
        val maxH = ok.maxOf { it.second }
        var last: Throwable? = null
        for (side in intArrayOf(AiSheet.MAX_SIDE, 3072, 2048)) {
            var sheet: Bitmap? = null
            try {
                val g = AiSheet.grid(pages.size, aspect, maxH, side)
                sheet = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(sheet)
                canvas.drawColor(GUTTER)
                val white = Paint().apply { color = Color.WHITE }
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                val cells = mutableListOf<AiSheet.Cell>()
                for ((i, f) in pages.withIndex()) {
                    val (cx, cy) = g.cell(i)
                    canvas.drawRect(cx.toFloat(), cy.toFloat(), (cx + g.cellW).toFloat(), (cy + g.cellH).toFloat(), white)
                    val (w, h) = sizes[i]
                    val fit = AiSheet.fit(g.cellW, g.cellH, w, h)
                    val dst = Rect(cx + fit[0], cy + fit[1], cx + fit[0] + fit[2], cy + fit[1] + fit[3])
                    if (w > 0 && h > 0) {
                        var sample = 1
                        while (w / (sample * 2) >= fit[2] && h / (sample * 2) >= fit[3]) sample *= 2
                        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { bmp ->
                            canvas.drawBitmap(bmp, null, dst, paint); bmp.recycle()
                        }
                    }
                    // 쪽 ID 자리에는 쪽 번호
                    cells += AiSheet.Cell((firstIndex + i + 1).toLong(), firstIndex + i + 1, dst.left, dst.top, dst.width(), dst.height(), w, h)
                }
                out.outputStream().buffered().use { sheet.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                return AiSheet.Sheet(group, index, count, g.width, g.height, fingerprint(sheet), crc(out), cells)
            } catch (e: OutOfMemoryError) {
                last = e
                out.delete()
            } finally {
                sheet?.recycle()
            }
        }
        throw last ?: IOException("시트를 만들지 못했어요")
    }

    fun fingerprint(bmp: Bitmap): ByteArray {
        val small = Bitmap.createScaledBitmap(bmp, AiSheet.FP, AiSheet.FP, true)
        val px = IntArray(AiSheet.FP * AiSheet.FP)
        small.getPixels(px, 0, AiSheet.FP, 0, 0, AiSheet.FP, AiSheet.FP)
        if (small !== bmp) small.recycle()
        return ByteArray(px.size) { i ->
            val c = px[i]
            ((Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000).toByte()
        }
    }

    fun crc(f: File): Long {
        val c = CRC32()
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val r = input.read(buf); if (r < 0) break; c.update(buf, 0, r) }
        }
        return c.value
    }

    /** 파일의 지문 + 크기 */
    fun fingerprintOf(f: File): Triple<ByteArray, Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= 256 && o.outHeight / (sample * 2) >= 256) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return try { Triple(fingerprint(bmp), o.outWidth, o.outHeight) } finally { bmp.recycle() }
    }
}
