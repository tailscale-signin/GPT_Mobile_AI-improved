package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.di.TOKEN_PREF_FILE
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Small, nonsecret routing journal; importing an app backup never resets this device's tour. */
@Singleton
class OnboardingStore internal constructor(
    private val open: () -> SharedPreferences,
    private val previousInstallation: () -> Boolean
) {
    internal constructor(open: () -> SharedPreferences) : this(open, { false })

    @Inject constructor(@ApplicationContext context: Context) : this(
        { context.getSharedPreferences("welcome_introduction", Context.MODE_PRIVATE) },
        {
            @Suppress("DEPRECATION")
            val installed = context.packageManager.getPackageInfo(context.packageName, 0)
            // An APK can be updated before the user ever opens it. Only pre-update app data
            // indicates that a pre-journal installation was actually used.
            hadSettingsBeforeUpdate(
                installed.firstInstallTime,
                installed.lastUpdateTime,
                context.preferencesDataStoreFile(TOKEN_PREF_FILE).lastModified()
            )
        }
    )

    private val writes = Mutex()

    internal suspend fun read(): OnboardingProgress = withContext(Dispatchers.IO) { writes.withLock { readSaved() } }

    /** Used only for a missing journal; a saved incomplete tour always wins. */
    internal suspend fun isExistingInstallation(): Boolean = withContext(Dispatchers.IO) { previousInstallation() }

    internal suspend fun update(transform: (OnboardingProgress) -> OnboardingProgress): OnboardingProgress = withContext(Dispatchers.IO) {
        writes.withLock {
            val next = transform(readSaved()).copy(initialized = true)
            check(
                open().edit()
                    .putInt("version", next.version)
                    .putInt("page", next.page)
                    .putInt("completed_version", next.completedVersion)
                    .putBoolean("restore_pending", next.restorePending)
                    .putString("restore_baseline", next.restoreBaseline)
                    .commit()
            ) { "Introduction progress could not be saved. Please try again." }
            next
        }
    }

    private fun readSaved(): OnboardingProgress = open().let {
        if (!it.contains("version")) return@let OnboardingProgress()
        OnboardingProgress.restore(it.getInt("version", 1), it.getInt("page", 0), it.getInt("completed_version", 0)).copy(
            restorePending = it.getBoolean("restore_pending", false),
            restoreBaseline = it.getString("restore_baseline", null)
        )
    }
}
