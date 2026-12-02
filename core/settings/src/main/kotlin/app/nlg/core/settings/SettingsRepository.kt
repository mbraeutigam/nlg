package app.nlg.core.settings

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Settings for the whole app (docs/09 §2): DataStore with versioned JSON, as [StateFlow]. Camera, viewfinder,
 * development and export read [current] or collect [settings].
 */
class SettingsRepository private constructor(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store: DataStore<AppSettings> = open(scope) { File(context.filesDir, "settings/app.json") }

    /** Capabilities of the device (determined on first use, 09 §2). */
    val capabilities: DeviceCapabilities by lazy { DeviceCapabilities.of(context) }

    private val data = readable(store.data)

    val settings: StateFlow<AppSettings> = data.stateIn(scope, SharingStarted.Eagerly,
        runBlocking { data.first() })

    val current: AppSettings get() = settings.value

    /**
     * Effective mode ([AppSettings.activeUiMode]) as its own flow: emits only when the mode changes, not on
     * every other setting. For controllers that react to it directly (docs/34 §8).
     */
    val uiMode: StateFlow<UiMode> = combine(settings, UiMode.testOverride) { s, _ -> s.activeUiMode }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, settings.value.activeUiMode)

    suspend fun update(change: (AppSettings) -> AppSettings) {
        store.updateData(change)
    }

    fun updateAsync(change: (AppSettings) -> AppSettings) {
        scope.launch {
            // Write error (storage full): log instead of crashing; the setting then stays unchanged
            try {
                update(change)
            } catch (e: IOException) {
                android.util.Log.w("nlg.settings", "Settings not saved", e)
            }
        }
    }

    internal object JsonSerializer : Serializer<AppSettings> {
        override val defaultValue = AppSettings()
        override suspend fun readFrom(input: InputStream): AppSettings = try {
            val text = input.readBytes().decodeToString()
            if (text.isBlank()) defaultValue else AppSettings.fromJson(JSONObject(text))
        } catch (e: JSONException) {
            throw CorruptionException("settings unreadable", e)
        }

        override suspend fun writeTo(t: AppSettings, output: OutputStream) {
            output.write(t.toJson().toString(2).encodeToByteArray())
        }
    }

    companion object {
        @Volatile private var instance: SettingsRepository? = null

        /** Corrupt file (CorruptionException): replace with the defaults instead of crashing on every start. */
        internal fun open(scope: CoroutineScope, produceFile: () -> File): DataStore<AppSettings> = DataStoreFactory.create(
            serializer = JsonSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler { AppSettings() },
            scope = scope,
            produceFile = produceFile,
        )

        /**
         * Read error (IOException): return defaults instead of crashing; the file stays untouched. After [retryMs]
         * collect again, otherwise the flow would end and later changes would never arrive.
         */
        internal fun readable(data: Flow<AppSettings>, retryMs: Long = 1_000): Flow<AppSettings> =
            data.retryWhen { e, _ ->
                if (e !is IOException) return@retryWhen false
                emit(AppSettings())
                delay(retryMs)
                true
            }

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) { instance ?: SettingsRepository(context.applicationContext).also { instance = it } }

        /**
         * Starts reading the settings file on a background thread, as early as possible at app start. A later [get]
         * on the main thread then only waits for the rest of the read instead of doing all of it before the first frame.
         */
        fun preload(context: Context) {
            if (instance != null) return
            val app = context.applicationContext
            Thread({ runCatching { get(app) } }, "nlg-settings").start()
        }
    }
}

/** Capabilities that decide whether options are active or grayed out with a reason (09 §1). */
data class DeviceCapabilities(val wideColorDisplay: Boolean, val location: Boolean, val rotationSensor: Boolean,
                              /** A back camera detects faces (autofocus on faces, docs/18 §2.4). */
                              val faceDetection: Boolean = true) {
    companion object {
        fun of(context: Context): DeviceCapabilities {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val pm = context.packageManager
            return DeviceCapabilities(
                wideColorDisplay = display?.isWideColorGamut == true,
                location = pm.hasSystemFeature("android.hardware.location"),
                rotationSensor = pm.hasSystemFeature("android.hardware.sensor.gyroscope") ||
                    pm.hasSystemFeature("android.hardware.sensor.accelerometer"),
                faceDetection = faceDetection(context),
            )
        }

        private fun faceDetection(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(android.hardware.camera2.CameraManager::class.java) ?: return false
            cm.cameraIdList.any { id ->
                val ch = cm.getCameraCharacteristics(id)
                ch.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
                    android.hardware.camera2.CameraMetadata.LENS_FACING_BACK &&
                    (ch.get(android.hardware.camera2.CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0) > 0
            }
        }.getOrDefault(false)
    }
}
