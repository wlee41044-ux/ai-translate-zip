package io.github.aitranslatezip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import io.github.aitranslatezip.core.AiSheet
import io.github.aitranslatezip.core.AiZip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val PICK_TYPES = arrayOf("image/*", "application/zip", "application/x-zip-compressed", "application/octet-stream")

private fun toast(ctx: Context, s: String, long: Boolean = false) = Toast.makeText(ctx, s, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

private fun copy(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("번역 지시문", text))
}

private fun uriOf(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)

private fun formatBytes(n: Long): String = when {
    n >= 1L shl 30 -> "%.1fGB".format(n / (1L shl 30).toDouble())
    n >= 1L shl 20 -> "%.1fMB".format(n / (1L shl 20).toDouble())
    else -> "${n / 1024}KB"
}

/** 화면 가장자리(상태바·내비게이션 바·키보드) 피하기 */
private val Edge = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)

// ---------------- 홈: 사진 넣기 · 번역본 가져오기 · 책 목록 ----------------

@Composable
fun HomeScreen(shared: List<Uri>, onSharedTaken: () -> Unit, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by Library.books.collectAsState()
    val ver by Library.version.collectAsState()
    var creating by remember { mutableStateOf<List<Uri>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var messages by remember { mutableStateOf<List<String>>(emptyList()) }
    var pending by remember { mutableStateOf<List<Importer.Pending>>(emptyList()) }
    var askShared by remember { mutableStateOf<List<Uri>?>(null) }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { askShared = shared; onSharedTaken() } }

    fun doImport(uris: List<Uri>) = scope.launch {
        busy = "번역본 읽는 중…"
        try {
            val r = Importer.import(ctx, uris)
            messages = r.messages
            pending = r.pending
        } finally { busy = null }
    }
    val pickNew = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) creating = it }
    val pickResult = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) doImport(it) }

    LazyColumn(Modifier.fillMaxSize().then(Edge), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("AI 번역 ZIP", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { go(Screen.Prompt) }) { Text("지시서 고치기") }
            }
            Text(
                "1) 만화 사진을 한 번에 골라 넣으면 쪽 순서대로 ZIP(지시서 포함)이나 이미지 시트로 만들어요.\n" +
                    "2) ChatGPT·Gemini·Claude 같은 AI 앱에 보내 번역·식질을 맡겨요.\n" +
                    "3) 돌려받은 ZIP·시트를 [번역본 가져오기]로 넣으면 쪽마다 끼워 넣고, 갤러리나 ZIP 으로 저장해요.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pickNew.launch(PICK_TYPES) }, enabled = busy == null) { Text("사진 넣기") }
                OutlinedButton(onClick = { pickResult.launch(PICK_TYPES) }, enabled = busy == null) { Text("번역본 가져오기") }
            }
            Text("사진 여러 장이나 ZIP 을 고르세요. 쪽 순서는 파일 이름 순(1, 2, … 10)이에요.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            busy?.let { Column { Text(it, style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(Modifier.fillMaxWidth()) } }
        }
        if (books.isEmpty()) item { Text("아직 넣은 책이 없어요.", color = MaterialTheme.colorScheme.outline) }
        items(books, key = { it.id }) { b ->
            val done = remember(b.id, ver) { Library.translated(ctx, b).size }
            Card(Modifier.fillMaxWidth().clickable { go(Screen.Book(b.id)) }) {
                Column(Modifier.padding(12.dp)) {
                    Text(b.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("${b.pages.size}쪽 · 번역 코드 ${AiZip.code(b.code)}" + if (done > 0) " · 번역본 $done/${b.pages.size}" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }

    creating?.let { uris ->
        var title by remember(uris) { mutableStateOf(Library.suggestTitle(ctx, uris)) }
        AlertDialog(
            onDismissRequest = { creating = null },
            title = { Text("새 책 (${uris.size}개 고름)") },
            text = {
                Column {
                    Text("책 제목 (AI 에게 알려 주고 파일 이름에 써요)", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(title, { title = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    creating = null
                    scope.launch {
                        busy = "사진 넣는 중…"
                        try {
                            val b = Library.create(ctx, uris, title) { i, n -> busy = "사진 넣는 중… (${i + 1}/$n)" }
                            go(Screen.Book(b.id))
                        } catch (e: Exception) {
                            toast(ctx, e.message ?: "넣지 못했어요", true)
                        } finally { busy = null }
                    }
                }) { Text("만들기") }
            },
            dismissButton = { TextButton(onClick = { creating = null }) { Text("취소") } },
        )
    }

    askShared?.let { uris ->
        AlertDialog(
            onDismissRequest = { askShared = null },
            title = { Text("받은 파일 ${uris.size}개") },
            text = { Text("새 책으로 만들까요, 아니면 AI 가 돌려준 번역본인가요?") },
            confirmButton = { Button(onClick = { askShared = null; creating = uris }) { Text("새 책으로") } },
            dismissButton = { TextButton(onClick = { askShared = null; doImport(uris) }) { Text("번역본으로 넣기") } },
        )
    }

    if (messages.isNotEmpty() && pending.isEmpty()) AlertDialog(
        onDismissRequest = { messages = emptyList() },
        title = { Text("번역본 가져오기") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { for (m in messages) Text("· $m") } },
        confirmButton = { TextButton(onClick = { messages = emptyList() }) { Text("확인") } },
    )

    pending.firstOrNull()?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = pending.drop(1); if (pending.isEmpty()) Importer.discard(ctx) },
            title = { Text("「${p.name}」 은 어느 책인가요?") },
            text = {
                if (books.isEmpty()) Text("넣은 책이 없어요.")
                else LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(books, key = { it.id }) { b ->
                        Text("${b.title} (${b.pages.size}쪽)", maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().clickable {
                            val n = Importer.apply(ctx, b, p.pages)
                            messages = messages + "「${b.title.take(30)}」 번역본 ${n}쪽 넣었어요"
                            pending = pending.drop(1)
                            if (pending.isEmpty()) Importer.discard(ctx)
                        }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pending = pending.drop(1); if (pending.isEmpty()) Importer.discard(ctx) }) { Text("건너뛰기") } },
        )
    }
}

// ---------------- 책: 만들기 · 보내기 · 번역본 ----------------

@Composable
fun BookScreen(id: Long, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val books by Library.books.collectAsState()
    val b = books.firstOrNull { it.id == id } ?: run { LaunchedEffect(Unit) { go(Screen.Home) }; return }
    val ver by Library.version.collectAsState()
    val prog by Maker.progress.collectAsState()
    val made = remember(id, ver) { Maker.made(ctx, id) }
    val done = remember(id, ver) { Library.translated(ctx, b).size }
    var asking by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<File?>(null) }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val f = saving; saving = null
        if (uri != null && f != null) scope.launch { toast(ctx, if (Saver.copyTo(ctx, f, uri)) "저장했어요" else "저장하지 못했어요") }
    }
    val saveImage = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        val f = saving; saving = null
        if (uri != null && f != null) scope.launch { toast(ctx, if (Saver.copyTo(ctx, f, uri)) "저장했어요" else "저장하지 못했어요") }
    }
    val pickResult = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            busy = "번역본 읽는 중…"
            try {
                val r = Importer.import(ctx, uris)
                // 어느 책인지 모르는 ZIP 은 이 책으로
                val extra = r.pending.map { p -> "「${p.name}」 번역본 ${Importer.apply(ctx, b, p.pages)}쪽 넣었어요" }
                Importer.discard(ctx)
                toast(ctx, (r.messages + extra).joinToString("\n").ifEmpty { "넣은 쪽이 없어요" }, true)
            } finally { busy = null }
        }
    }

    LazyColumn(Modifier.fillMaxSize().then(Edge), contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { go(Screen.Home) }) { Text("← 목록") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { renaming = true }) { Text("제목 바꾸기") }
            }
            Text(b.title, style = MaterialTheme.typography.titleLarge)
            Text("${b.pages.size}쪽 · 번역 코드 ${AiZip.code(b.code)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        }
        // 1) AI 에 보낼 것 만들기
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("AI 에 보내기", style = MaterialTheme.typography.titleSmall)
                    val p = prog?.takeIf { it.bookId == id }
                    if (p != null && !p.finished) {
                        Text("${p.message} (${p.done}/${p.total}쪽)", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { if (p.total > 0) p.done.toFloat() / p.total else 0f }, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = { Maker.cancel() }) { Text("멈추기") }
                    } else {
                        p?.error?.let { Text("못 만들었어요: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Button(onClick = { asking = true }) { Text(if (made == null) "ZIP·시트 만들기" else "다시 만들기") }
                    }
                    made?.let { m ->
                        Text(
                            if (m.sheet) "[보내기] 로 시트를 한꺼번에 AI 앱에 보내고, 복사된 지시문을 붙여넣어 보내세요."
                            else "[보내기] 로 ZIP 을 AI 앱에 보내고 \"안에 든 지시서대로 해 줘\" (복사돼요). 여러 개면 하나씩.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        for (s in m.sets) {
                            if (m.sets.size > 1 || !m.sheet) Text(s.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = {
                                    copy(ctx, s.prompt)
                                    toast(ctx, "지시문을 복사했어요 — AI 앱에서 붙여넣고 보내세요", true)
                                    val send = if (s.files.size == 1) Intent(Intent.ACTION_SEND).setType(if (m.sheet) "image/jpeg" else "application/zip")
                                        .putExtra(Intent.EXTRA_STREAM, uriOf(ctx, s.files[0]))
                                    else Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg")
                                        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(s.files.map { uriOf(ctx, it) }))
                                    send.putExtra(Intent.EXTRA_TEXT, s.prompt).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    ctx.startActivity(Intent.createChooser(send, "번역할 AI 앱 고르기"))
                                }) { Text(if (m.sheet) "보내기 (${s.files.size}장)" else "보내기") }
                                TextButton(onClick = { copy(ctx, s.prompt); toast(ctx, "지시문을 복사했어요") }) { Text("지시문 복사") }
                            }
                            for (f in s.files) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${f.name} · ${formatBytes(f.length())}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { saving = f; if (m.sheet) saveImage.launch(f.name) else saveZip.launch(f.name) }) { Text("저장") }
                            }
                        }
                        TextButton(onClick = { Maker.deleteMade(ctx, id) }) { Text("만든 파일 지우기") }
                    }
                }
            }
        }
        // 2) 번역본
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("번역본 $done / ${b.pages.size}쪽", style = MaterialTheme.typography.titleSmall)
                    Text("AI 가 돌려준 ZIP 이나 시트 그림을 넣으세요 (여러 개 한꺼번에 돼요). 다른 앱에서 [공유] → [AI 번역 ZIP] 으로 넣어도 돼요.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickResult.launch(PICK_TYPES) }, enabled = busy == null) { Text("번역본 가져오기") }
                        OutlinedButton(onClick = { go(Screen.View(id)) }) { Text("보기") }
                    }
                    if (done > 0) {
                        Text("저장할 때 번역본이 없는 쪽은 원본으로 채워요.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = {
                                scope.launch {
                                    busy = "갤러리에 저장하는 중…"
                                    val n = runCatching { Saver.toGallery(ctx, b) { i, t -> busy = "갤러리에 저장하는 중… (${i + 1}/$t)" } }.getOrDefault(0)
                                    busy = null
                                    toast(ctx, "사진 앱 「AI번역/${b.title.take(20)}」 앨범에 ${n}장 저장했어요", true)
                                }
                            }, enabled = busy == null) { Text("갤러리에 저장") }
                            OutlinedButton(onClick = {
                                scope.launch {
                                    busy = "ZIP 만드는 중…"
                                    val z = runCatching { Saver.buildZip(ctx, b) }.getOrNull()
                                    busy = null
                                    if (z != null) { saving = z; saveZip.launch(z.name) }
                                }
                            }, enabled = busy == null) { Text("ZIP 저장") }
                            TextButton(onClick = {
                                scope.launch {
                                    val z = runCatching { Saver.buildZip(ctx, b) }.getOrNull() ?: return@launch
                                    val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uriOf(ctx, z))
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    ctx.startActivity(Intent.createChooser(send, "번역본 보내기"))
                                }
                            }, enabled = busy == null) { Text("공유") }
                        }
                        TextButton(onClick = { Library.clearTranslations(ctx, b) }) { Text("번역본 지우기", color = MaterialTheme.colorScheme.error) }
                    }
                    busy?.let { Text(it, style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
            }
        }
        item { TextButton(onClick = { deleting = true }) { Text("이 책 지우기", color = MaterialTheme.colorScheme.error) } }
    }

    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("어떻게 보낼까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("AI 앱은 한 번에 그릴 수 있는 그림 수가 적어요. 나누면 ZIP 이 여러 개 생기고 하나씩 보내면 돼요.", style = MaterialTheme.typography.bodySmall)
                for ((label, n) in listOf("ZIP · 5쪽씩 (추천)" to 5, "ZIP · 10쪽씩" to 10, "ZIP · 3쪽씩" to 3, "ZIP · 나누지 않음" to 0)) {
                    Text(label, modifier = Modifier.fillMaxWidth().clickable { asking = false; Maker.startZip(ctx, b, n) }.padding(vertical = 10.dp))
                }
                Text(
                    "이미지 시트 (ZIP 을 못 받는 AI 앱용)\n쪽들을 격자로 붙인 큰 그림 ${AiSheet.sheetCount(b.pages.size)}장 · 한 장에 최대 ${AiSheet.perSheet(b.pages.size)}쪽",
                    modifier = Modifier.fillMaxWidth().clickable { asking = false; Maker.startSheets(ctx, b) }.padding(vertical = 10.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { asking = false }) { Text("취소") } },
    )
    if (renaming) {
        var t by remember { mutableStateOf(b.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("제목 바꾸기") },
            text = { OutlinedTextField(t, { t = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { Button(onClick = { renaming = false; Library.rename(ctx, b, t) }) { Text("바꾸기") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("취소") } },
        )
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("이 책을 지울까요?") },
        text = { Text("넣은 사진·번역본·만든 파일을 이 앱에서 지워요. 갤러리에 저장한 건 남아요.") },
        confirmButton = { TextButton(onClick = { deleting = false; Library.delete(ctx, b); go(Screen.Home) }) { Text("지우기") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("취소") } },
    )
}

// ---------------- 보기: 원본 ↔ 번역본 ----------------

@Composable
fun ViewerScreen(id: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val b = Library.get(id) ?: return onBack()
    val ver by Library.version.collectAsState()
    val ko = remember(id, ver) { Library.translated(ctx, b) }
    var showKo by remember { mutableStateOf(ko.isNotEmpty()) }
    Column(Modifier.fillMaxSize().then(Edge)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = onBack) { Text("← 뒤로") }
            Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { showKo = true }, enabled = ko.isNotEmpty() && !showKo) { Text("번역본") }
            TextButton(onClick = { showKo = false }, enabled = showKo) { Text("원본") }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items((1..b.pages.size).toList(), key = { it }) { no ->
                val f = if (showKo) ko[no] ?: Library.page(ctx, b, no) else Library.page(ctx, b, no)
                Column {
                    AsyncImage(model = f, contentDescription = "${no}쪽", contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
                    if (showKo && ko[no] == null) Text("${no}쪽 · 번역본 없음 (원본)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(4.dp))
                }
            }
        }
    }
}

// ---------------- 지시서 고치기 ----------------

@Composable
fun PromptScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(Library.promptBody(ctx)) }
    Column(Modifier.fillMaxSize().then(Edge).imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 뒤로") }
            Text("번역 지시서", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Text(
            "ZIP·시트에 넣는 지시서 본문이에요. 맨 위의 책 제목·쪽 범위·번역 코드·돌려줄 파일 이름은 앱이 따로 붙여요. " +
                "시트 지시문은 이 본문의 「## 0.」「## 2.」「## 3.」「## 5.」 장을 가져다 써요. 고친 뒤 만드는 ZIP·시트부터 적용돼요.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().weight(1f), textStyle = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { Library.setPromptBody(ctx, text); toast(ctx, "저장했어요"); onBack() }) { Text("저장") }
            OutlinedButton(onClick = { text = AiZip.PROMPT_BODY }) { Text("기본으로") }
            TextButton(onClick = {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.takeIf { it.isNotBlank() }?.let { text = it } ?: toast(ctx, "클립보드가 비었어요")
            }) { Text("붙여넣기로 바꾸기") }
        }
    }
}
