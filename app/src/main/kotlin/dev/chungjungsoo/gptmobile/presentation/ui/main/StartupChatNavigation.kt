package dev.chungjungsoo.gptmobile.presentation.ui.main

import dev.chungjungsoo.gptmobile.presentation.common.Route

internal const val ACTION_ASSIST_HIGHLIGHTS = "dev.chungjungsoo.gptmobile.OPEN_ASSIST_HIGHLIGHTS"

internal fun assistHighlightDestination(action: String?, homeAvailable: Boolean): String? =
    Route.CHAT_LIST.takeIf { action == ACTION_ASSIST_HIGHLIGHTS && homeAvailable }

/** A launcher entry may open a fresh chat once; restored state and explicit destinations win. */
internal fun shouldOpenStartupChat(
    pendingLauncherEntry: Boolean,
    currentRoute: String?,
    hasPendingDestination: Boolean
): Boolean = pendingLauncherEntry && currentRoute == Route.CHAT_LIST && !hasPendingDestination
