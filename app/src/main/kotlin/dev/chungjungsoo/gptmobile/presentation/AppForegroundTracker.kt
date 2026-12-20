package dev.chungjungsoo.gptmobile.presentation

import android.app.Application
import dev.chungjungsoo.gptmobile.data.readiness.ApplicationVisibility

/** Registers the shared application lifecycle observer. */
object AppForegroundTracker : Application.ActivityLifecycleCallbacks by ApplicationVisibility {
    val visibility get() = ApplicationVisibility.visibility
    val isBackgrounded get() = ApplicationVisibility.isBackgrounded
}
