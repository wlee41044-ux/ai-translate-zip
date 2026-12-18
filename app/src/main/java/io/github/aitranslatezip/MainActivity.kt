package io.github.aitranslatezip

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    /** 공유로 받은 사진·ZIP (화면이 물어봄: 새 책 / 번역본) */
    private var shared by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Library.load(this)
        if (savedInstanceState == null) take(intent)
        setContent {
            MaterialTheme {
                Surface {
                    var screen by androidx.compose.runtime.remember { mutableStateOf<Screen>(Screen.Home) }
                    BackHandler(enabled = screen != Screen.Home) {
                        screen = when (val s = screen) { is Screen.View -> Screen.Book(s.id); else -> Screen.Home }
                    }
                    when (val s = screen) {
                        Screen.Home -> HomeScreen(shared = shared, onSharedTaken = { shared = emptyList() }, go = { screen = it })
                        is Screen.Book -> BookScreen(s.id, go = { screen = it })
                        is Screen.View -> ViewerScreen(s.id, onBack = { screen = Screen.Book(s.id) })
                        Screen.Prompt -> PromptScreen(onBack = { screen = Screen.Home })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(i: Intent?) {
        i ?: return
        val uris = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(i))
            Intent.ACTION_SEND_MULTIPLE -> streams(i)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) shared = uris
    }

    @Suppress("DEPRECATION")
    private fun stream(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
}

sealed interface Screen {
    data object Home : Screen
    data class Book(val id: Long) : Screen
    data class View(val id: Long) : Screen
    data object Prompt : Screen
}
