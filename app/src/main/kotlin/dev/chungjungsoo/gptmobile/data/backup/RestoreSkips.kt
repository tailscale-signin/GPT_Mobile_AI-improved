package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.coroutines.CancellationException

/** One optional part of a backup that stays as it is on this device. */
data class RestoreNotice(val section: CompleteBackupSection, val text: String)

/**
 * Collects the optional parts that cannot be used while everything else is restored.
 *
 * Benchmark results, plugin packages or imported health data must never decide whether the user
 * gets their chats back. Each of them is checked on its own, before anything on the device
 * changes, and the reason is shown with Debug Mode off too.
 */
internal class RestoreSkips {
    private val collected = linkedSetOf<RestoreNotice>()
    private val left = mutableSetOf<CompleteBackupSection>()

    val notices: List<RestoreNotice> get() = collected.toList()

    /** Sections of which nothing is restored. */
    val sections: Set<CompleteBackupSection> get() = left

    val text: String get() = collected.map { it.text }.distinct().joinToString("") { " $it" }

    fun add(section: CompleteBackupSection, text: String, whole: Boolean = false) {
        collected += RestoreNotice(section, text)
        if (whole) left += section
    }

    fun leaveOut(section: CompleteBackupSection) {
        left += section
    }

    /** Returns null and keeps the current data when this part cannot be used. */
    suspend fun <T : Any> optional(section: CompleteBackupSection, text: String, whole: Boolean = false, check: suspend () -> T): T? = try {
        check()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        add(section, text, whole)
        null
    }
}

/** Small files of optional parts that passed their own check. */
internal class RestoreOptionalFiles(val paths: Set<String>, val benchmarkJson: String?)
