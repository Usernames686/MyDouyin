package dev.margbug.mydouyin.tv.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import dev.margbug.mydouyin.tv.BuildConfig
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Outcome of starting the in-process Go core. */
sealed interface CoreStart {
    data class Ready(val endpoint: CoreEndpoint) : CoreStart
    /** The APK was built without libmydouyin_core.so (e.g. `--skip-core`). */
    data class LibraryMissing(val reason: String) : CoreStart
    data class Failed(val message: String) : CoreStart
}

/** Starts and stops the Go core through [CoreBridge]; both calls are idempotent on the Go side. */
object CoreRuntime {
    suspend fun start(context: Context, systemProxy: String): CoreStart = withContext(Dispatchers.IO) {
        CoreBridge.loadError?.let { return@withContext CoreStart.LibraryMissing(it.message ?: it.toString()) }
        val config = CoreStartConfig(
            deviceId = deviceId(context),
            deviceName = deviceName(context),
            appVersion = BuildConfig.VERSION_NAME,
            systemProxy = systemProxy,
        )
        val raw = runCatching {
            CoreBridge.startCore(
                context.filesDir.resolve("core").apply { mkdirs() }.absolutePath,
                context.cacheDir.resolve("core").apply { mkdirs() }.absolutePath,
                CoreJson.encodeToString(CoreStartConfig.serializer(), config),
            )
        }.getOrElse { return@withContext CoreStart.Failed(it.message ?: it.toString()) }
        parse(raw)
    }

    fun parse(raw: String): CoreStart {
        val endpoint = runCatching { CoreJson.decodeFromString(CoreEndpoint.serializer(), raw) }
            .getOrElse { return CoreStart.Failed("startCore 返回了无法解析的结果") }
        return when {
            endpoint.error.isNotEmpty() -> CoreStart.Failed(endpoint.error)
            endpoint.apiBaseUrl.isEmpty() || endpoint.token.isEmpty() -> CoreStart.Failed("startCore 没有返回 apiBaseUrl/token")
            else -> CoreStart.Ready(endpoint)
        }
    }

    fun stop() {
        if (CoreBridge.isLoaded) runCatching { CoreBridge.stopCore() }
    }

    fun trimMemory(level: Int) {
        if (CoreBridge.isLoaded) runCatching { CoreBridge.trimMemory(level) }
    }

    private fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences("core", Context.MODE_PRIVATE)
        return prefs.getString("deviceId", null) ?: "android-tv-${UUID.randomUUID()}".also {
            prefs.edit().putString("deviceId", it).apply()
        }
    }

    private fun deviceName(context: Context): String {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        } else {
            null
        }
        return name?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }
}
