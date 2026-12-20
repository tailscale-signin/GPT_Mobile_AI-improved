package dev.chungjungsoo.gptmobile.data.network.gateway

import android.app.Application
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteTableLockedException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GatewayReservationLockTest {
    @Test fun transientContentionRecoversTheSameCommandBeforeDispatch() = runTest {
        var attempts = 0
        val result = gatewayStorageOperation("reserve_command") {
            when (++attempts) {
                1 -> throw SQLiteDatabaseLockedException()
                2 -> throw IllegalStateException(SQLiteTableLockedException())
                else -> "original-command"
            }
        }
        assertEquals("original-command", result)
        assertEquals(3, attempts)
    }

    @Test fun wrappedLockRetriesButWrappedOwnershipRejectionNeverBecomesAStorageFault() = runTest {
        var attempts = 0
        val result = gatewayStorageOperation("reserve_command") {
            if (++attempts == 1) throw java.io.IOException(SQLiteDatabaseLockedException())
            "original-command"
        }
        assertEquals("original-command", result)
        assertEquals(2, attempts)
        val rejected = GatewayTurnRejected(GatewayTurnRejected.Reason.OWNER, SQLiteDatabaseLockedException())
        val failure = runCatching {
            gatewayStorageOperation("reserve_command") {
                attempts++
                throw java.io.IOException(rejected)
            }
        }.exceptionOrNull()
        assertTrue(failure === rejected)
        assertEquals(3, attempts)
    }

    @Test fun lockRetriesAreBoundedAndPermanentErrorsAreNotRepeated() = runTest {
        for ((cause, limit) in listOf(SQLiteDatabaseLockedException() to 3, SQLiteFullException() to 1)) {
            var attempts = 0
            val error = runCatching {
                gatewayStorageOperation("read_recovery_run") {
                    attempts++
                    throw cause
                }
            }.exceptionOrNull()
            assertTrue(error is GatewayReservationFailure)
            assertEquals(limit, attempts)
        }
    }
}
