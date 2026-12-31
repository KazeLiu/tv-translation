package com.tvtranslation.system

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.tvtranslation.BuildConfig
import com.tvtranslation.data.Settings
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class Release(val version: String, val url: String, val client: OkHttpClient)

fun Context.install(apk: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", apk)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(intent)
}

fun latest(s: Settings): Release? {
    val client = if (s.proxy.isEmpty()) s.network.content else s.network.transport
    val request = Request.Builder().url(s.proxy + s.releaseApi).build()
    val body = client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
        JSONObject(it.body!!.string())
    }
    val version = body.getString("tag_name").removePrefix("v")
    val parts = version.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
    val installed = BuildConfig.VERSION_NAME.substringBefore('-').split('.').mapNotNull(String::toIntOrNull)
    if (parts.size != 3 || installed.size != 3) return null
    val change = parts.indices.firstOrNull { parts[it] != installed[it] } ?: return null
    if (parts[change] < installed[change]) return null
    val files = body.getJSONArray("assets")
    val links = (0 until files.length()).mapNotNull { i ->
        files.getJSONObject(i).optString("browser_download_url").toHttpUrlOrNull()?.takeIf { it.isHttps }
    }
    for (abi in Build.SUPPORTED_ABIS.toList() + "universal") {
        val link = links.firstOrNull { it.pathSegments.last().endsWith("-$abi.apk") } ?: continue
        return Release(version, s.proxy + link.toString(), client)
    }
    throw IOException("缺少兼容安装包")
}

fun Context.download(release: Release): File {
    val dir = File(cacheDir, "updates").apply { mkdirs() }
    val tmp = File.createTempFile("release", ".apk", dir)
    val apk = File(dir, "latest.apk")
    try {
        release.client.newCall(Request.Builder().url(release.url).build()).execute().use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            val input = it.body!!.byteStream()
            tmp.outputStream().use { out -> input.copyTo(out) }
        }
        val info = packageManager.getPackageArchiveInfo(tmp.path, 0)
        if (info == null || info.packageName != packageName || info.versionName != release.version) {
            throw IOException("安装包信息不匹配")
        }
        if (!tmp.renameTo(apk)) throw IOException("无法保存更新")
        return apk
    } finally {
        tmp.delete()
    }
}
