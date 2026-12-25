package com.sonneto.naitoolandroid

import android.os.BatteryManager.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PanelSessionTest {
    @Test fun batteryLevelAndChargingStateAreIndependent() {
        assertEquals("电量 50%  ·  充电中", batteryLabel(100, 200, BATTERY_STATUS_CHARGING, BATTERY_PLUGGED_USB))
        assertEquals("电量 100%  ·  已充满", batteryLabel(100, 100, BATTERY_STATUS_FULL, BATTERY_PLUGGED_AC))
        assertEquals("电量 80%  ·  接电未充电", batteryLabel(80, 100, BATTERY_STATUS_NOT_CHARGING, BATTERY_PLUGGED_WIRELESS))
        assertEquals("电量 80%  ·  未接电", batteryLabel(80, 100, BATTERY_STATUS_DISCHARGING, 0))
        assertEquals("电量 —  ·  状态未知", batteryLabel(-1, 0, BATTERY_STATUS_UNKNOWN, -1))
    }

    @Test fun displayVisitsAllRegionsWithoutParkingOnOneSpot() {
        val random = kotlin.random.Random(81)
        val positions = List(1000) { panelPosition(it, random) }
        positions.chunked(25).forEach { cycle ->
            assertEquals(25, cycle.map { (x, y) -> (x * 5).toInt() to (y * 5).toInt() }.toSet().size)
        }
        positions.zipWithNext { a, b ->
            assertTrue(a.first in 0f..1f && a.second in 0f..1f)
            assertTrue(kotlin.math.abs(a.first - b.first) >= .2f)
            assertTrue(kotlin.math.abs(a.second - b.second) >= .2f)
        }
        assertNotEquals(positions[0], positions[25])
    }

    private val output = ByteArrayOutputStream()
    private var closed = false
    private fun session(replies: String) = PanelSession(PanelLink(
        ByteArrayInputStream(replies.toByteArray()), output, { false }, { closed = true }
    ))

    @Test fun deniedOrUnsupportedNeverSendsOff() = runBlocking {
        assertEquals(PanelResult.DENIED, session("su denied\n").run(false, { true }, { true }) { fail() })
        assertTrue(closed)
        assertEquals(PanelResult.UNSUPPORTED, session("unsupported\n").run(false, { true }, { true }) { fail() })
        assertEquals(0, output.size())
    }

    @Test fun staleRootGrantDoesNotBlankScreen() = runBlocking {
        val outcome = session("ready\n").run(false, { false }, { true }) { fail() }
        assertEquals(PanelResult.DONE, outcome)
        assertEquals(0, output.size())
        assertTrue(closed)
    }

    @Test fun foregroundLossRestoresPanel() = runBlocking {
        var focus = true
        val status = session("ready\ndark\nrestored\n").run(false, { true }, { focus }) { focus = false }
        assertEquals(PanelResult.DONE, status)
        assertEquals("off\nrestore\n", output.toString())
        assertTrue(closed)
    }

    @Test fun serviceEndRestoresPanel() = runBlocking {
        var working = true
        val status = session("ready\ndark\nrestored\n").run(false, { working }, { true }) { working = false }
        assertEquals(PanelResult.DONE, status)
        assertEquals("off\nrestore\n", output.toString())
        assertTrue(closed)
    }

    @Test fun cancelledUiClosesInputToGuard() = runBlocking {
        val dark = CompletableDeferred<Unit>()
        val job = launch { session("ready\ndark\n").run(false, { true }, { true }) { dark.complete(Unit) } }
        withTimeout(3000) { dark.await() }
        job.cancelAndJoin()
        assertTrue(closed)
    }
}
