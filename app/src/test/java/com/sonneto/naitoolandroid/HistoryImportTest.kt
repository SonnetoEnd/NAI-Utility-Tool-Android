package com.sonneto.naitoolandroid

import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HistoryImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun readsOnlyRootPngAndCalendarSubfolders() = runBlocking {
        val scanned = mutableListOf<String>()
        val result = scanHistory("root") { parent, _ ->
            scanned += parent
            HistoryListing(when (parent) {
                "root" -> listOf(
                    HistoryNode("a", "2024-02-29", true),
                    HistoryNode("bad", "2023-02-29", true),
                    HistoryNode("nested", "other", true),
                    HistoryNode("b", "2024-12-31", true),
                    HistoryNode("c", "2024-12-30", true),
                    HistoryNode("p1", "NAI-20240228-000000-000-a.png", false),
                    HistoryNode("jpg", "other.jpg", false)
                )
                "a" -> listOf(HistoryNode("root", "2024-11-30", true), HistoryNode("ignored", "2024-12-23", true),
                    HistoryNode("p2", "Cat.PNG", false))
                "b" -> listOf(HistoryNode("p3", "dog.png", false), HistoryNode("p3", "duplicate.png", false))
                "c" -> throw SecurityException("permission revoked")
                else -> error("unrelated directory")
            })
        }
        assertEquals(listOf("root", "b", "c", "a"), scanned)
        assertEquals(1, result.failed)
        assertFalse(result.clipped)
        assertEquals(listOf("p3", "p2", "p1"), result.pictures.map { it.doc.id })
        assertEquals("p2", result.pictures.filterHistory(null, "cat.png").single().doc.id)
        assertEquals("p3", result.pictures.filterHistory(LocalDate.parse("2024-12-31"), "dog").single().doc.id)
        assertEquals(2, result.pictures.filterHistory(null, "2024-02").size)
    }

    @Test fun externalTimestampAndFolderDateArePreserved() {
        val pic = HistoryNode("a", "NAI-SR-20251201-143055-007-123.png", false, modified = 888)
        val imported = pic.timed(LocalDate.parse("2025-12-02"), ZoneOffset.UTC)
        assertEquals(LocalDate.parse("2025-12-02"), imported.day)
        assertEquals(LocalTime.of(14, 30, 55, 7_000_000),
            java.time.Instant.ofEpochMilli(imported.timestamp).atZone(ZoneOffset.UTC).toLocalTime())
        assertEquals("2025-12-01", pic.timed(null, ZoneOffset.UTC).day.toString())
        assertEquals("1970-01-01", pic.copy(name = "other.png").timed(null, ZoneOffset.UTC).day.toString())
        assertFalse(pic.copy(size = HISTORY_IMAGE_BYTES + 1).timed(null).allowed)
    }

    @Test fun capsHugeDirectories() = runBlocking {
        val catalog = scanHistory("root") { _, budget ->
            assertTrue(budget <= 12000)
            HistoryListing(List(3200) { HistoryNode(it.toString(), "image$it.png", false) })
        }
        assertTrue(catalog.clipped)
        assertEquals(3000, catalog.pictures.size)
    }

    @Test fun exactByteDuplicatesAreExcludedEvenAfterRenaming() = runBlocking {
        val file = folder.newFile("first.png").apply { writeBytes("abcd".toByteArray()) }
        val index = HistoryDedup(listOf(file), emptyList())
        val output = ByteArrayOutputStream()
        val same = "abcd".byteInputStream().historyHash(output)
        val other = "wxyz".byteInputStream().historyHash()
        assertArrayEquals("abcd".toByteArray(), output.toByteArray())
        assertTrue(index.duplicate(4, same))
        assertFalse(index.duplicate(4, other))
        index.remember(other)
        assertTrue(index.duplicate(4, other))
        assertTrue(HistoryDedup(emptyList(), listOf(same)).duplicate(4, same))
        assertTrue(runCatching { "abcd".byteInputStream().historyHash(limit = 2) }.isFailure)
    }

    @Test fun metadataDoesNotReuseCurrentWorkspaceValues() {
        val sd = webUiData("sky\nNegative prompt: rain\nSteps: 17, Sampler: Euler a, CFG scale: 4, Seed: 123, Size: 512x768")
        val img = Inspected(File("input.png"), 512, 768, sd, "SD", png = true)
        val settings = img.historyOptions()
        assertEquals("sky", settings.positive)
        assertEquals("rain", settings.negative)
        assertEquals("123", settings.seed)
        assertEquals(17, settings.steps)
        assertTrue(settings.refs.isEmpty())
        val blank = img.copy(info = null).historyOptions()
        assertEquals(512, blank.width)
        assertEquals(768, blank.height)
        assertEquals("", blank.positive)
    }
}
