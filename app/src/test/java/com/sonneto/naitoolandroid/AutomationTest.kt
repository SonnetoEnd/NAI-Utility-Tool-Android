package com.sonneto.naitoolandroid

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AutomationTest {
    @Test fun numericNotification() {
        assertEquals("1/100", AutoProgress(100).counter)
        assertEquals("3/100", AutoProgress(100, 2).counter)
        assertEquals("3/100", AutoProgress(100, 3, waitUntil = 10).counter)
        assertEquals("3/3", AutoProgress(3, 3).counter)
        assertEquals("12/∞", AutoProgress(0, 11).counter)
    }

    @Test fun limitsAndDelays() {
        val base = AutomationSettings()
        assertEquals(100, base.limit)
        repeat(2000) { assertTrue(base.nextDelay() in 5000..15000) }
        assertEquals(500L, base.copy(minMs = 500,maxMs = 500).nextDelay())
        base.copy(limit = 0).validate()
        base.copy(limit = 100000, maxMs = 3600000).validate()
        listOf(base.copy(limit = -1),base.copy(limit = 100001),base.copy(minMs = 499),
            base.copy(maxMs = 4000),base.copy(maxMs = 3600001),base.copy(retries = mapOf(429 to -2))).forEach {
            assertThrows(IllegalArgumentException::class.java) { it.validate() }
        }
        val stored = json.fromJson(json.toJson(base), AutomationSettings::class.java)
        assertEquals(base, stored)
    }

    @Test fun retryConsumesBudgetAndSuccessResetsCounter() = runBlocking {
        val batch = AutomationRun(AutomationSettings(500,500,4))
        val states = mutableListOf<AutoProgress>()
        var n = 0
        val result = batch.execute({ states.add(it) }) {
            batch.beforeSend()
            if (++n % 2 == 1) throw ApiFailure(400)
        }
        assertNull(result.error)
        assertEquals(4,n)
        assertEquals(2,result.state.success)
        assertEquals(0,result.state.remaining)
        assertEquals(3,states.count { it.waitUntil != null })
        assertEquals(2,states.count { it.retryStatus == 400 })
    }

    @Test fun noRetryForPaymentOrAmbiguousFailures(): Unit = runBlocking {
        for (e in listOf(ApiFailure(402),ApiFailure(504),IOException("timeout"))) {
            val batch = AutomationRun(AutomationSettings(500,500,0))
            val result = batch.execute({}) { batch.beforeSend(); throw e }
            assertEquals(1,result.state.completed)
            assertSame(e, result.error)
        }
        val rejected = AutomationRun(AutomationSettings()).execute({}) { error("preflight") }
        assertEquals(0,rejected.state.completed)
    }

    @Test fun consecutiveErrorLimit(): Unit = runBlocking {
        val batch = AutomationRun(AutomationSettings(500,500,0))
        val result = batch.execute({}) { batch.beforeSend(); throw ApiFailure(401) }
        assertEquals(2,result.state.completed)
        assertEquals(401,(result.error as ApiFailure).status)
    }

    @Test fun stopDuringWaitOrOutstandingRequest(): Unit = runBlocking {
        withTimeout(1500L) {
            val batch = AutomationRun(AutomationSettings(3600000,3600000,0))
            val started = CompletableDeferred<Unit>()
            val job = async {
                batch.execute({ if (it.waitUntil != null) started.complete(Unit) }) {
                    batch.beforeSend()
                    throw ApiFailure(429)
                }
            }
            started.await()
            batch.stop()
            assertEquals(1,job.await().state.completed)
            assertTrue(job.await().state.stopping)
        }
        val active = AutomationRun(AutomationSettings(limit = 0))
        val result = active.execute({}) { active.beforeSend(); active.stop() }
        assertTrue(result.state.stopping)
        assertEquals(1,result.state.success)
        val preparing = AutomationRun(AutomationSettings())
        val stopped = preparing.execute({}) { preparing.stop(); preparing.beforeSend(); fail("posted after stop") }
        assertEquals(0,stopped.state.completed)
    }
}
