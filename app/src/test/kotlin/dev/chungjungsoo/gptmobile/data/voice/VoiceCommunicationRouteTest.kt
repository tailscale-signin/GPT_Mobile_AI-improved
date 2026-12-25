package dev.chungjungsoo.gptmobile.data.voice

import android.media.AudioDeviceInfo
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34, 36])
class VoiceCommunicationRouteTest {
    @Test fun matchingSystemModeAndDeviceAloneDoNotEstablishAppOwnership() {
        val fixture = Fixture()
        fixture.mode = AudioManager.MODE_IN_COMMUNICATION
        fixture.current = fixture.first
        assertFalse(fixture.route.isSelected)
        assertFalse(fixture.route.ownsCurrent())
        assertFalse(fixture.route.select(1))
        fixture.route.release()
        verify(exactly = 0) { fixture.manager.setCommunicationDevice(any()) }
        verify(exactly = 0) { fixture.manager.mode = any() }
        verify(exactly = 0) { fixture.manager.clearCommunicationDevice() }
    }

    @Test fun acceptedSelectionAndSwitchingRetainOnlyTheCurrentDevice() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        assertTrue(fixture.route.isSelected)
        assertTrue(fixture.route.ownsCurrent())
        assertTrue(fixture.route.select(1))
        verify(exactly = 1) { fixture.manager.setCommunicationDevice(fixture.first) }
        assertTrue(fixture.route.select(2))
        assertTrue(fixture.route.ownsCurrent())
        fixture.current = fixture.first
        assertFalse(fixture.route.ownsCurrent())
        fixture.current = fixture.second
        assertTrue(fixture.route.ownsCurrent())
        fixture.route.release()
        fixture.route.release()
        assertFalse(fixture.route.isSelected)
        assertFalse(fixture.route.ownsCurrent())
        verify(exactly = 1) { fixture.manager.clearCommunicationDevice() }
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun rejectedFirstSelectionWithdrawsTheAttemptedModeRequest() {
        val fixture = Fixture()
        fixture.accepted = false
        assertFalse(fixture.route.select(1))
        assertFalse(fixture.route.isSelected)
        assertFalse(fixture.route.ownsCurrent())
        fixture.route.release()
        verify(exactly = 1) { fixture.manager.clearCommunicationDevice() }
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun rejectedSwitchKeepsAnUnchangedConfirmedRoute() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        fixture.accepted = false
        assertFalse(fixture.route.select(2))
        assertTrue(fixture.route.isSelected)
        assertTrue(fixture.route.ownsCurrent())
        verify(exactly = 0) { fixture.manager.clearCommunicationDevice() }
        fixture.route.release()
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun unknownSelectionOutcomeWithdrawsItsRouteAndModeRequests() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        every { fixture.manager.setCommunicationDevice(fixture.second) } answers {
            fixture.current = fixture.second
            throw IllegalStateException("Route response was lost")
        }
        assertFalse(fixture.route.select(2))
        assertFalse(fixture.route.isSelected)
        assertFalse(fixture.route.ownsCurrent())
        verify(exactly = 1) { fixture.manager.clearCommunicationDevice() }
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun externalCallOrRouteChangeCannotRetainCaptureSettlingPermission() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        fixture.mode = AudioManager.MODE_IN_CALL
        assertFalse(fixture.route.ownsCurrent())
        assertFalse(fixture.route.select(2))
        fixture.mode = AudioManager.MODE_IN_COMMUNICATION
        fixture.current = fixture.second
        assertFalse(fixture.route.ownsCurrent())
        assertFalse(fixture.route.select(2))
        fixture.route.release()
        // Withdraw our own AudioService request; never replay the external call mode.
        verify(exactly = 0) { fixture.manager.mode = AudioManager.MODE_IN_CALL }
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun cleanupFailureRevokesOwnershipAndStillReleasesTheModeRequest() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        every { fixture.manager.clearCommunicationDevice() } answers {
            assertFalse(fixture.route.isSelected)
            assertFalse(fixture.route.ownsCurrent())
            throw IllegalStateException("Route cleanup failed")
        }
        fixture.route.release()
        fixture.route.release()
        assertFalse(fixture.route.isSelected)
        verify(exactly = 1) { fixture.manager.clearCommunicationDevice() }
        verify(exactly = 1) { fixture.manager.mode = AudioManager.MODE_NORMAL }
    }

    @Test fun releaseDuringThePlatformObservationCannotReturnStaleOwnership() {
        val fixture = Fixture()
        assertTrue(fixture.route.select(1))
        every { fixture.manager.communicationDevice } answers {
            fixture.route.release()
            fixture.first
        }
        assertFalse(fixture.route.ownsCurrent())
        assertFalse(fixture.route.isSelected)
    }

    @Test fun unavailableDeviceDoesNotChangeModeOrTheCurrentSelection() {
        val fixture = Fixture()
        assertFalse(fixture.route.select(3))
        assertFalse(fixture.route.isSelected)
        verify(exactly = 0) { fixture.manager.mode = any() }
        assertTrue(fixture.route.select(1))
        assertFalse(fixture.route.select(3))
        assertTrue(fixture.route.ownsCurrent())
        fixture.route.release()
    }

    private class Fixture {
        val manager = mockk<AudioManager>(relaxed = true)
        val first = mockk<AudioDeviceInfo>()
        val second = mockk<AudioDeviceInfo>()
        var mode = AudioManager.MODE_NORMAL
        var current: AudioDeviceInfo? = null
        var accepted = true
        val route = VoiceCommunicationRoute(manager)

        init {
            every { first.id } returns 1
            every { second.id } returns 2
            every { manager.availableCommunicationDevices } returns listOf(first, second)
            every { manager.communicationDevice } answers { current }
            every { manager.mode } answers { mode }
            every { manager.mode = any() } answers { mode = firstArg() }
            every { manager.setCommunicationDevice(any()) } answers {
                if (accepted) current = firstArg()
                accepted
            }
            every { manager.clearCommunicationDevice() } answers { current = null }
        }
    }
}
