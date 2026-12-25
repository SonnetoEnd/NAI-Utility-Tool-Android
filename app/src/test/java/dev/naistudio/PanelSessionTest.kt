package dev.naistudio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class PanelSessionTest {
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
