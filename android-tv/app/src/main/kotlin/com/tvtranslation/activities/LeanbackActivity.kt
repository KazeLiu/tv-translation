package com.tvtranslation.activities

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.MaterialTheme
import com.tvtranslation.data.settings
import com.tvtranslation.ui.LiveScreen
import com.tvtranslation.webserver.Remote
import kotlinx.coroutines.*
import java.io.IOException

@UnstableApi
class LeanbackActivity : ComponentActivity() {
    private val remote by lazy { Remote(this) }
    private var playbackVisible by mutableStateOf(false)
    private var pip = false
    private var address by mutableStateOf<String?>(null)
    private var serverStarted = false
    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun refreshLanAddress() {
        io.launch {
            val local = runCatching { remote.address() }.getOrNull()
            withContext(Dispatchers.Main) {
                if (local != null || address == null) address = local
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()
        val server = remote.server
        io.launch {
            try {
                server.start(wait = false)
                serverStarted = true
                val local = remote.address()
                withContext(Dispatchers.Main) { address = local }
            } catch (_: IOException) {
                withContext(Dispatchers.Main) { address = "配置服务启动失败" }
            }
        }
        setContent {
            val s by remember { settings }.collectAsState(initial = null)
            val current = s ?: return@setContent
            SideEffect { pip = current.pip }
            MaterialTheme {
                LiveScreen(
                    s = current,
                    visible = playbackVisible,
                    address = address,
                    pin = remote.pin,
                    onExit = { finish() },
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    override fun onStart() {
        super.onStart()
        playbackVisible = true
        if (serverStarted && address?.startsWith("http://") != true) {
            refreshLanAddress()
        }
    }

    override fun onStop() {
        playbackVisible = false
        super.onStop()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pip && Build.VERSION.SDK_INT >= 26 &&
            packageManager.hasSystemFeature("android.software.picture_in_picture")
        ) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        }
    }

    override fun onDestroy() {
        io.cancel()
        runCatching { remote.server.stop(0, 500) }
        super.onDestroy()
    }
}
