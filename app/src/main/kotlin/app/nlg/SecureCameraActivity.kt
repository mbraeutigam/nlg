package app.nlg

import app.nlg.core.design.LocalSecureSince
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.nlg.core.design.LocalProMode
import app.nlg.core.design.NlgTheme
import app.nlg.core.engine.NlgEngine
import app.nlg.core.media.RollService
import app.nlg.core.settings.CrashReports
import app.nlg.core.settings.SettingsRepository
import app.nlg.core.settings.UiMode
import app.nlg.feature.gallery.GalleryScreen
import app.nlg.feature.viewfinder.ViewfinderScreen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Camera from the lock screen (camera button, power button twice): viewfinder above the lock, gallery only with the
 * photos of this session. Settings, presets and development space open only after unlocking, in the normal app.
 * When the screen turns off, the session ends.
 */
class SecureCameraActivity : ComponentActivity() {
    private var since = System.currentTimeMillis()  // photos from here on belong to the session
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsRepository.preload(this)  // read the settings file in parallel to the rest of the start
        // `since` (from when photos belong to the lock screen session) survives a configuration change (e.g. light/dark),
        // otherwise the gallery would be empty afterwards. The value is taken over only from the same process (same process
        // start time) and never later than now, so that no older photos become visible after a process restart.
        since = restoreSince(savedInstanceState?.getLong(KEY_SINCE), savedInstanceState?.getLong(KEY_PROCESS),
            android.os.Process.getStartElapsedRealtime(), since)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        NlgEngine.setCacheDir(cacheDir.absolutePath)
        CrashReports.install(this) { dir -> NlgEngine.crashReports(dir) }
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        setContent {
            val settingsRepo = remember { SettingsRepository.get(this) }
            val appSettings by settingsRepo.settings.collectAsState()
            NlgTheme { CompositionLocalProvider(LocalProMode provides (appSettings.activeUiMode == UiMode.PRO)) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var gallery by rememberSaveable { mutableStateOf(false) }
                    BackHandler(enabled = gallery) { gallery = false }
                    if (gallery) {
                        GalleryScreen(onBack = { gallery = false }, secureSince = since,
                            onDarkroom = { unlockThen(Screen.DARKROOM, it) })
                    } else {
                        CompositionLocalProvider(LocalSecureSince provides since) {
                            ViewfinderScreen(onBack = { finish() }, onGallery = { gallery = true },
                                onSettings = { unlockThen(Screen.SETTINGS) }, onPresets = { unlockThen(Screen.PRESETS) },
                                onDarkroom = {
                                    // Finding the last capture reads files: on IO as in MainActivity
                                    lifecycleScope.launch {
                                        val shot = withContext(Dispatchers.IO) { RollService.get(this@SecureCameraActivity).latestShot() }
                                        unlockThen(Screen.DARKROOM, shot)
                                    }
                                })
                        }
                    }
                }
            } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_SINCE, since)
        outState.putLong(KEY_PROCESS, android.os.Process.getStartElapsedRealtime())
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        super.onDestroy()
    }

    /** After unlocking, opens [screen] in the normal app, in the development space with [dng]. */
    private fun unlockThen(screen: Screen, dng: File? = null) {
        val open = {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, screen.name)
                .apply { dng?.let { putExtra(MainActivity.EXTRA_DNG, it.absolutePath) } }
                // An already running NLG gets the screen via onNewIntent instead of a second MainActivity on top
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) open()
        else keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = open()
        })
    }

    private companion object {
        const val KEY_SINCE = "secureSince"
        const val KEY_PROCESS = "secureProcess"
    }
}
