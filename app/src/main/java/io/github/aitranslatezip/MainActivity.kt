package io.github.aitranslatezip

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.ContextCompat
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

    var albums by remember { mutableStateOf<List<Gallery.Album>?>(null) }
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

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) make(it) }
    // 갤러리식 사진 고르기: 고른 순서 그대로 쪽 순서
    val pickPhotos = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxOf(2, MediaStore.getPickImagesMaxLimit())),
    ) { if (it.isNotEmpty()) make(it, keepOrder = true) }
    fun openAlbums() = scope.launch { albums = withContext(Dispatchers.IO) { Gallery.albums(ctx) } }
    val perms = if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    val askPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) openAlbums() else Toast.makeText(ctx, "사진 접근을 허용해야 앨범을 볼 수 있어요", Toast.LENGTH_LONG).show()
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
                TextButton(onClick = { made = null }, modifier = Modifier.padding(top = 10.dp)) { Text("다른 사진 보내기") }
            }
            else -> {
                Button(onClick = {
                    if (perms.any { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }) openAlbums() else askPerm.launch(perms)
                }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Text("갤러리 앨범 통째로", style = MaterialTheme.typography.titleLarge)
                }
                Text("앨범의 사진을 파일 이름 순으로 다 담아요", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                OutlinedButton(
                    onClick = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("갤러리에서 사진 골라 보내기", style = MaterialTheme.typography.titleMedium) }
                Text("고른 순서가 쪽 순서예요", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
                TextButton(onClick = { pick.launch(arrayOf("image/*", "application/zip")) }) { Text("파일·ZIP 에서 고르기") }
            }
        }
    }
    AlbumHost(albums, onPick = { a ->
        albums = null
        scope.launch {
            val uris = withContext(Dispatchers.IO) { Gallery.photos(ctx, a.id) }
            make(uris, title = a.name, keepOrder = true)
        }
    }, onClose = { albums = null })
}

@Composable
private fun AlbumHost(albums: List<Gallery.Album>?, onPick: (Gallery.Album) -> Unit, onClose: () -> Unit) {
    if (albums != null) AlbumDialog(albums, onPick, onClose)
}

private fun size(n: Long) = if (n >= 1L shl 20) "%.1fMB".format(n / (1L shl 20).toDouble()) else "${n / 1024}KB"

/** 갤러리 앨범 고르기 */
@Composable
private fun AlbumDialog(albums: List<Gallery.Album>, onPick: (Gallery.Album) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("앨범 고르기") },
        text = {
            if (albums.isEmpty()) Text("보이는 앨범이 없어요. (사진 일부만 허용했다면 설정에서 모든 사진을 허용해 주세요)")
            else LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(albums, key = { it.id }) { a ->
                    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, a.cover) {
                        value = withContext(Dispatchers.IO) { Gallery.thumb(ctx, a.cover)?.asImageBitmap() }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(a) }.padding(vertical = 6.dp),
                    ) {
                        Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                            thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(a.name, style = MaterialTheme.typography.titleSmall)
                            Text("${a.count}장", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("닫기") } },
    )
}
