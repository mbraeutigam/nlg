package app.nlg

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/**
 * Delete the remembered look before each test (docs/22 §2): otherwise the viewfinder starts with the preset that an earlier
 * test chose last, instead of the default film. Registered as the runner argument "listener" (app/build.gradle.kts).
 */
class FreshLookListener : RunListener() {
    override fun testStarted(description: Description) {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("nlg_ui", android.content.Context.MODE_PRIVATE).edit().remove("last_look").commit()
    }
}
