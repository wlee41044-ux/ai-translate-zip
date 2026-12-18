package io.github.aitranslatezip

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.material3.AlertDialog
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

    fun make(uris: List<Uri>, title: String? = null, keepOrder: Boolean = false) = scope.launch {
        made = null
        busy = "사진 읽는 중…"
        try {
            made = Zipper.make(ctx, uris, title, keepOrder) { busy = it }
        } catch (e: Exception) {
            Toast.makeText(ctx, e.message ?: "ZIP 을 만들지 못했어요", Toast.LENGTH_LONG).show()
        } finally {
            busy = null
        }
    }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { make(shared); onSharedTaken() } }

    // 사진 가져오기: 갤러리 앱·내 파일 앱 중 고르기 (여러 장)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data ?: return@rememberLauncherForActivityResult
        val uris = data.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        if (uris.isNotEmpty()) make(uris)
    }
    var choosing by remember { mutableStateOf(false) }
    // 갤러리 앱을 못 찾으면 안드로이드 사진 고르기
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxOf(2, MediaStore.getPickImagesMaxLimit()))) {
        if (it.isNotEmpty()) make(it)
    }
    fun launch(i: Intent?, fallback: () -> Unit) {
        if (i == null) return fallback()
        try { pick.launch(i) } catch (e: android.content.ActivityNotFoundException) { fallback() }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val z = made?.zip
        if (uri != null && z != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { out -> z.inputStream().use { it.copyTo(out) } } != null }.getOrDefault(false)
            }
            Toast.makeText(ctx, if (ok) "저장했어요" else "저장하지 못했어요", Toast.LENGTH_SHORT).show()
        }
    }

    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text("사진 가져올 곳") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    choosing = false
                    launch(Pickers.gallery(ctx)) { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("갤러리", style = MaterialTheme.typography.titleMedium) }
                Button(onClick = {
                    choosing = false
                    launch(Pickers.files(ctx, mine = true)) { launch(Pickers.files(ctx, mine = false)) {} }
                }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("내 파일", style = MaterialTheme.typography.titleMedium) }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text("취소") } },
    )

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
                TextButton(onClick = { made = null }, modifier = Modifier.padding(top = 10.dp)) { Text("다른 사진 가져오기") }
            }
            else -> Button(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                Text("사진 가져오기", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

private fun size(n: Long) = if (n >= 1L shl 20) "%.1fMB".format(n / (1L shl 20).toDouble()) else "${n / 1024}KB"

/** 갤러리 앱 / 내 파일 앱으로 사진 여러 장 고르기 */
private object Pickers {
    private val GALLERIES = listOf("com.sec.android.gallery3d", "com.google.android.apps.photos", "com.miui.gallery", "com.coloros.gallery3d", "com.oneplus.gallery", "com.android.gallery3d")
    private val FILES = listOf("com.sec.android.app.myfiles", "com.mi.android.globalFileexplorer", "com.google.android.apps.nbu.files")

    /** 폰의 갤러리 앱 (삼성 갤러리 우선). 없으면 null */
    fun gallery(ctx: Context): Intent? {
        val base = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        val pkgs = ctx.packageManager.queryIntentActivities(base, 0).map { it.activityInfo.packageName }
        val pkg = GALLERIES.firstOrNull { it in pkgs } ?: pkgs.firstOrNull { "gallery" in it || "photos" in it } ?: return null
        return Intent(base).setPackage(pkg)
    }

    /** [mine] = 삼성 "내 파일" 같은 파일 앱으로, 아니면 안드로이드 파일 고르기. 사진·ZIP */
    fun files(ctx: Context, mine: Boolean): Intent? {
        val base = Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/zip", "application/x-zip-compressed"))
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        if (!mine) return base
        val pkgs = ctx.packageManager.queryIntentActivities(base, 0).map { it.activityInfo.packageName }
        return FILES.firstOrNull { it in pkgs }?.let { Intent(base).setPackage(it) }
    }
}
