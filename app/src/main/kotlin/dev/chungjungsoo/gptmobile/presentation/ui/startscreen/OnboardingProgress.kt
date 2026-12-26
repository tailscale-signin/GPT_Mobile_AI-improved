package dev.chungjungsoo.gptmobile.presentation.ui.startscreen

/** Tour state is independent of profiles, restored data and permission choices. */
internal data class OnboardingProgress(
    val initialized: Boolean = false,
    val version: Int = CURRENT_VERSION,
    val page: Int = 0,
    val completedVersion: Int = 0,
    val restorePending: Boolean = false,
    val restoreBaseline: String? = null
) {
    val completed: Boolean get() = completedVersion >= CURRENT_VERSION

    fun atPage(page: Int): OnboardingProgress = copy(initialized = true, version = CURRENT_VERSION, page = page.coerceIn(0, LAST_PAGE))
    fun complete(): OnboardingProgress = copy(initialized = true, version = CURRENT_VERSION, page = LAST_PAGE, completedVersion = maxOf(completedVersion, CURRENT_VERSION), restorePending = false, restoreBaseline = null)
    fun awaitingRestore(committedIdentity: String?): OnboardingProgress = copy(initialized = true, restorePending = true, restoreBaseline = committedIdentity)
    fun reconcileRestore(committedIdentity: String?): OnboardingProgress =
        if (restorePending && committedIdentity != null && committedIdentity != restoreBaseline) complete() else this

    /** Only installations that predate this journal can inherit completed onboarding. */
    fun initializeForStartup(existingInstallation: Boolean): OnboardingProgress = when {
        initialized -> this
        existingInstallation -> complete()
        else -> copy(initialized = true)
    }

    companion object {
        const val CURRENT_VERSION = 1

        // Extending the optional tour must not re-onboard completed installations.
        const val LAST_PAGE = 6

        fun restore(version: Int, page: Int, completedVersion: Int): OnboardingProgress = OnboardingProgress(
            initialized = true,
            version = maxOf(1, version),
            page = if (version == CURRENT_VERSION) page.coerceIn(0, LAST_PAGE) else 0,
            completedVersion = completedVersion.coerceAtLeast(0)
        )
    }
}

internal fun hadSettingsBeforeUpdate(installed: Long, updated: Long, settingsWritten: Long): Boolean =
    installed > 0L && updated > installed && settingsWritten in installed until updated

enum class WelcomeDestination { INTRODUCTION, SETUP, MIGRATION, HOME }

/** Established installations stay established even when their final AI profile is removed. */
internal fun welcomeDestination(progress: OnboardingProgress, hasProfiles: Boolean, hasLegacyProfiles: Boolean): WelcomeDestination = when {
    !progress.completed -> WelcomeDestination.INTRODUCTION
    hasProfiles -> WelcomeDestination.HOME
    hasLegacyProfiles -> WelcomeDestination.MIGRATION
    else -> WelcomeDestination.SETUP
}
