package dev.chungjungsoo.gptmobile.data.workspace

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceReminderParserTest {
    @Test fun ovenRequestWorksInBothOrdersAndWithSpokenNumbers() {
        listOf(
            "remind me in 30 mins to turn off the oven",
            "Remind me in 30 minutes, to turn off the oven.",
            "Please remind me, in half an hour, to turn off the oven!",
            "Could you please remind me to turn off the oven in thirty minutes?",
            "Hey Nexus, set a reminder to turn off the oven in 30min.",
            "Set a reminder for thirty minutes to turn off the oven, please.",
            "Remind me to turn off the oven, in 30 mins, please!"
        ).forEach { command ->
            assertTrue(command, VoiceReminderParser.isCommand(command))
            assertEquals(command, VoiceReminder("turn off the oven", 30), VoiceReminderParser.parse(command))
        }
    }

    @Test fun aLocationWithoutASecondDeadlineIsPartOfTheReminder() {
        val command = "Remind me in 30 minutes to turn off the oven in the kitchen"
        assertEquals(VoiceReminder("turn off the oven in the kitchen", 30), VoiceReminderParser.parse(command))
    }

    @Test fun boundedRelativeTimesPreserveTheSubject() {
        mapOf(
            "a minute" to 1L,
            "twenty-five minutes" to 25L,
            "an hour" to 60L,
            "an hour and a half" to 90L,
            "one and a half hours" to 90L,
            "2 hrs and 15 mins" to 135L,
            "two hours forty five minutes" to 165L,
            "three days" to 4320L,
            "a week" to 10080L,
            "525600 minutes" to 525600L
        ).forEach { (interval, expected) ->
            assertEquals(interval, VoiceReminder("call Ana", expected), VoiceReminderParser.parse("Remind me to call Ana in $interval."))
        }
    }

    @Test fun memoryQueriesExamplesAndNegationStayConversational() {
        listOf(
            "Remind me what we discussed last week",
            "Remind me how to bake bread in 30 minutes",
            "Can you remind me who won yesterday?",
            "Explain how to set a reminder in 10 minutes",
            "Don't remind me to call Ana in 10 minutes",
            "If I say remind me in 10 minutes to call Ana, what happens?"
        ).forEach { text ->
            assertFalse(text, VoiceReminderParser.isCommand(text))
            assertNull(text, VoiceReminderParser.parse(text))
        }
    }

    @Test fun uncertainTimesStayLocalWithoutCreatingATask() {
        listOf(
            "remind me to do something",
            "Remind me in 30 minutes",
            "Remind me tomorrow at noon to leave",
            "Remind me in 30 minutes to turn off the oven in 15 minutes",
            "Remind me in 30 minutes to turn off the oven in the kitchen in ten minutes",
            "Remind me to check the oven in the kitchen after five minutes in 30 minutes",
            "Remind me to check in five minutes in twenty minutes",
            "Remind me in 30 minutes to check after half an hour",
            "Please remind me in ninety ten minutes to leave",
            "Remind me in 0 minutes to leave",
            "Remind me in -5 minutes to leave",
            "Remind me in 1.5 hours to leave",
            "Remind me in 99999999999999999999999 days to leave",
            "Remind me in 525601 minutes to leave",
            "Remind me in 1 hour and 75 minutes to leave",
            "Remind me in an hour to " + "A".repeat(241)
        ).forEach { command ->
            assertTrue(command, VoiceReminderParser.isCommand(command))
            assertNull(command, VoiceReminderParser.parse(command))
        }
    }

    @Test fun confirmationReflectsDeliverySettingsWithoutExposingTheTask() {
        val request = VoiceReminder("private details", 30)
        val options = AssistOptions(enabled = true, notifications = true, quiet = true)
        fun at(hour: Int) = LocalDate.of(2026, 12, 31).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        fun response(hour: Int) = request.confirmation(options, at(hour), true)
        assertFalse(response(8).contains("quiet hours"))
        assertFalse(response(20).contains("quiet hours"))
        assertTrue(response(21).contains("quiet hours"))
        assertTrue(response(22).contains("quiet hours"))
        assertTrue(response(7).contains("quiet hours"))
        assertTrue(response(12).contains("Android may delay"))
        assertFalse(response(12).contains("private details"))
        assertTrue(request.confirmation(options.copy(notifications = false), at(12), false).contains("Alerts are off"))
        assertTrue(request.confirmation(options, at(12), false).contains("blocked"))
    }
}
