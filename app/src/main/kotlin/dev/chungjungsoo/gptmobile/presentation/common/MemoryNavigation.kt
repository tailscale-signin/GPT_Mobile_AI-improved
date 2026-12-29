package dev.chungjungsoo.gptmobile.presentation.common

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavHostController

/** Shared by the full page, settings sheets and Home overlays. */
internal class MemoryNavigation(private val controller: NavHostController?) {
    val available get() = controller != null

    private fun open(destination: String) {
        controller?.navigate(destination) { launchSingleTop = true }
    }

    fun library(tab: String = "Memories") = open(Route.FACT_VAULT + "?tab=" + Uri.encode(tab))
    fun assistant() = open(Route.VIRTUAL_ASSIST)
    fun profiles() = open(Route.AI_PLATFORMS)
    fun source(chatId: Int, messageId: Int?) = open("chat_room/$chatId?targetMessageId=${messageId ?: -1}")
}

internal val LocalMemoryNavigation = staticCompositionLocalOf { MemoryNavigation(null) }
