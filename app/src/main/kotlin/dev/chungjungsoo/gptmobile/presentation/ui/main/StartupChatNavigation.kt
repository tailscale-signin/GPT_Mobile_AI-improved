package dev.chungjungsoo.gptmobile.presentation.ui.main

import dev.chungjungsoo.gptmobile.presentation.common.Route

/** A launcher entry may open a fresh chat once; restored state and explicit destinations win. */
internal fun shouldOpenStartupChat(
    pendingLauncherEntry: Boolean,
    currentRoute: String?,
    hasPendingDestination: Boolean
): Boolean = pendingLauncherEntry && currentRoute == Route.CHAT_LIST && !hasPendingDestination
