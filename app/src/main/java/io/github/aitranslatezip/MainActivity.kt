package io.github.aitranslatezip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 한 화면: [사진 보내기] → ZIP 만들기 → [ZIP 받기] */
class MainActivity : ComponentActivity() {
    /** 다른 앱에서 [공유] 로 받은 사진 */
    private var shared by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        setContent {
            MaterialTheme { Surface { Main(shared, onSharedTaken = { shared = emptyList() }) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    @Suppress("DEPRECATION")
    private fun take(i: Intent?) {
        i ?: return
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) shared = uris
    }
}

@Composable
private fun Main(shared: List<Uri>, onSharedTaken: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var made by remember { mutableStateOf<Zipper.Made?>(null) }

    fun make(uris: List<Uri>) = scope.launch {
        made = null
        busy = "사진 읽는 중…"
        try {
            made = Zipper.make(ctx, uris) { busy = it }
        } catch (e: Exception) {
            Toast.makeText(ctx, e.message ?: "ZIP 을 만들지 못했어요", Toast.LENGTH_LONG).show()
        } finally {
            busy = null
        }
    }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { make(shared); onSharedTaken() } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) make(it) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val z = made?.zip
        if (uri != null && z != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { out -> z.inputStream().use { it.copyTo(out) } } != null }.getOrDefault(false)
            }
            Toast.makeText(ctx, if (ok) "저장했어요" else "저장하지 못했어요", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("AI 번역 ZIP", style = MaterialTheme.typography.headlineMedium)
        Text(
            "만화 사진을 고르면 쪽 순서대로 담고 번역 지시서를 넣은 ZIP 을 만들어요.",
            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 28.dp),
        )
        val m = made
        when {
            busy != null -> {
                Text(busy!!)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
            }
            m != null -> {
                Text("ZIP 이 준비됐어요 · ${m.pages}쪽 · ${size(m.zip.length())}", style = MaterialTheme.typography.titleMedium)
                Text(m.zip.name, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp))
                Button(onClick = { save.launch(m.zip.name) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Text("ZIP 받기", style = MaterialTheme.typography.titleLarge)
                }
                OutlinedButton(onClick = { send(ctx, m) }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("AI 앱으로 바로 보내기") }
                TextButton(onClick = { made = null }, modifier = Modifier.padding(top = 10.dp)) { Text("다른 사진 보내기") }
            }
            else -> Button(onClick = { pick.launch(arrayOf("image/*", "application/zip")) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                Text("사진 보내기", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

private fun size(n: Long) = if (n >= 1L shl 20) "%.1fMB".format(n / (1L shl 20).toDouble()) else "${n / 1024}KB"

/** AI 앱으로 공유 + "지시서대로 해 줘" 를 클립보드에 */
private fun send(ctx: Context, m: Zipper.Made) {
    val text = "안에 든 지시서(PROMPT_번역지시서.txt)대로 해 줘."
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("지시", text))
    Toast.makeText(ctx, "「$text」 를 복사했어요 — AI 앱에서 붙여넣으세요", Toast.LENGTH_LONG).show()
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", m.zip)
    val i = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, text)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "AI 앱 고르기"))
}
