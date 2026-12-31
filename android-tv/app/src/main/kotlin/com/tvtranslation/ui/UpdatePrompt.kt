package com.tvtranslation.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
        tv.toast(text)
    }

    LaunchedEffect(s.releaseApi, s.proxy, s.network, tv.checkUpdate) {
        offer = null
        if (s.releaseApi.isEmpty()) return@LaunchedEffect
        val manual = tv.checkUpdate > 0
        try {
            val release = withContext(Dispatchers.IO) { latest(s) }
            when {
                release == null -> if (manual) notify("当前已是最新版本")
                manual || release.version != s.lastReminder -> {
                    tv.edit { it.copy(lastReminder = release.version) }
                    if (manual || s.strongReminder) offer = release
                    else notify("发现新版本 v${release.version}，可在应用设置中更新")
                }
            }
        } catch (_: IOException) {
            if (manual) notify("检查更新失败，请检查网络或代理")
        } catch (_: JSONException) {
            if (manual) notify("发行信息格式错误")
        }
    }

    val release = offer ?: return
    Dialog(onDismissRequest = { if (!downloading) offer = null }) {
        Column(
            Modifier
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColor)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Badge("发现新版本", color = Cyan)
            Label("视译直播 v${release.version}", size = 21, weight = FontWeight.SemiBold)
            if (downloading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Spinner(Modifier.size(18.dp), Cyan)
                    Label("正在下载安装包，请稍候…", size = 14, color = Subtle)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Chip(if (downloading) "下载中…" else "立即更新", initial = true, selected = true) {
                    if (!downloading) downloading = true
                }
                Chip("稍后再说") { if (!downloading) offer = null }
            }
        }
    }
    if (downloading) LaunchedEffect(release) {
        try {
            val apk = withContext(Dispatchers.IO) { tv.context.download(release) }
            tv.context.install(apk)
            offer = null
        } catch (_: IOException) {
            notify("下载失败或安装包校验未通过")
        } catch (_: ActivityNotFoundException) {
            notify("未找到系统安装器")
        } finally {
            downloading = false
        }
    }
}
