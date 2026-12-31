package com.tvtranslation.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.tvtranslation.data.Settings
import com.tvtranslation.system.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException

@Composable
fun UpdatePrompt(tv: Tv, s: Settings) {
    var offer by remember { mutableStateOf<Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    fun notify(text: String) {
        Journal.record(text)
        Toast.makeText(tv.context, text, Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(s.releaseApi, s.proxy, s.network, tv.checkUpdate) {
        offer = null
        if (s.releaseApi.isEmpty()) return@LaunchedEffect
        val manual = tv.checkUpdate > 0
        try {
            val release = withContext(Dispatchers.IO) { latest(s) }
            when {
                release == null -> if (manual) notify("已是最新版本")
                manual || release.version != s.lastReminder -> {
                    tv.edit { it.copy(lastReminder = release.version) }
                    if (manual || s.strongReminder) offer = release
                    else notify("发现新版本 v${release.version}，可在应用设置中更新")
                }
            }
        } catch (_: IOException) {
            notify("检查更新失败")
        } catch (_: JSONException) {
            notify("发行信息格式错误")
        }
    }
    val release = offer ?: return
    Dialog(onDismissRequest = { if (!downloading) offer = null }) {
        Column(Modifier.background(PanelColor, CardShape).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Label("视译直播 v${release.version}", size = 22)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Chip(if (downloading) "下载中…" else "下载更新", initial = true) { downloading = true }
                Chip("稍后") { if (!downloading) offer = null }
            }
        }
    }
    if (downloading) LaunchedEffect(release) {
        try {
            val apk = withContext(Dispatchers.IO) { tv.context.download(release) }
            tv.context.install(apk)
            offer = null
        } catch (_: IOException) {
            notify("下载失败或安装包不匹配")
        } catch (_: ActivityNotFoundException) {
            notify("未找到系统安装器")
        } finally {
            downloading = false
        }
    }
}
