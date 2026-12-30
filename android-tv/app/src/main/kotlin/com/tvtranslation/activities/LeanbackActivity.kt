package com.tvtranslation.activities

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.MaterialTheme
import com.tvtranslation.data.*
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
    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val server = remote.server
        io.launch {
            try {
                server.start(wait = false)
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
                LiveScreen(current, playbackVisible, address, remote.pin)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        playbackVisible = true
    }

    override fun onStop() {
        playbackVisible = false
        super.onStop()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (pip && Build.VERSION.SDK_INT >= 26 &&
            packageManager.hasSystemFeature("android.software.picture_in_picture")) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().build())
        }
    }

    override fun onDestroy() {
        io.cancel()
        remote.server.stop(0, 500)
        super.onDestroy()
    }
}
