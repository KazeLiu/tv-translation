package com.tvtranslation.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

val http = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .build()

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val Context.store by preferencesDataStore("tv")
private val key = stringPreferencesKey("settings")

@Serializable
data class Translation(val enabled: Boolean = false, val source: String = "auto", val detected: String = "")

@Serializable
data class Settings(
    val playlist: String = "",
    val epg: String = "",
    val ua: String = "TVTranslation/1.0",
    val ws: String = "",
    val token: String = "",
    val target: String = "zh-CN",
    val mode: Int = 0,
    val size: Int = 26,
    val captionAlign: Int = 0, // 0 = 底部对齐, 1 = 顶部对齐
    val captionBottom: Int = 25,
    val captionTop: Int = 8,
    val background: Int = 50,
    val outline: Int = 2,
    val cacheHours: Int = 12,
    val simplify: Boolean = false,
    val sources: List<String> = emptyList(),
    val guides: List<String> = emptyList(),
    val hosts: Set<String> = emptySet(),
    val preferredRoutes: Map<String, String> = emptyMap(),
    val favorites: Set<String> = emptySet(),
    val recent: List<String> = emptyList(),
    val translation: Map<String, Translation> = emptyMap(),
    val last: String = "",
    val reverse: Boolean = false,
    val classic: Boolean = false,
    val channelLayout: Int = 0, // 0 = 侧边三栏（推荐）, 1 = 底部精简横栏
    val bufferTimeoutSec: Int = 10,
    val autoNextRoute: Boolean = true,
    val relayDelaySec: Int = 0,
    val liveEngine: String = "IJK",
    val channelEngines: Map<String, String> = emptyMap(),
    val boot: Boolean = false,
    val pip: Boolean = false,
    val debug: Boolean = false,
    val releaseApi: String = "",
    val proxy: String = "",
    val network: NetworkSettings = NetworkSettings(),
    val strongReminder: Boolean = false,
    val lastReminder: String = "",
    val aspect: Int = 0, // 0=原始, 1=16:9, 2=4:3, 3=拉伸, 4=裁剪全屏
    val clock: Int = 0,
    val density: Int = 100,
    val font: Int = 100,
)

private fun decode(raw: String?) = raw?.let {
    runCatching { json.decodeFromString<Settings>(it) }.getOrNull()
} ?: Settings()

val Context.settings get() = store.data.map { decode(it[key]) }

suspend fun Context.save(change: (Settings) -> Settings) {
    store.edit { it[key] = json.encodeToString(change(decode(it[key]))) }
}
