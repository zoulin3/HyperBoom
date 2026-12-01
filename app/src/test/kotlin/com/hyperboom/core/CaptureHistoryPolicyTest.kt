package com.hyperboom.core

import org.junit.Assert.*
import org.junit.Test

class CaptureHistoryPolicyTest {
    private fun entry(text: String, time: Long = 1, favorite: Boolean = false) =
        CaptureHistoryEntry(text, time, "ROOT_NODES", "com.example.reader", favorite)

    @Test fun disabledRecordingDoesNotMutateEvenExistingDuplicate() {
        val original = listOf(entry("keep", favorite = true))
        assertSame(original, CaptureHistoryPolicy.record(original, entry("keep", 99), enabled = false))
        assertSame(original, CaptureHistoryPolicy.record(original, entry("new"), enabled = false))
    }

    @Test fun blankAndOversizedTextAreNotPersistable() {
        val original = listOf(entry("keep"))
        listOf("", " \n\t", "x".repeat(CaptureHistoryPolicy.MAX_TEXT_LENGTH + 1)).forEach { text ->
            assertSame(original, CaptureHistoryPolicy.record(original, entry(text), enabled = true))
        }
        assertTrue(CaptureHistoryPolicy.eligible("x".repeat(CaptureHistoryPolicy.MAX_TEXT_LENGTH)))
    }

    @Test fun duplicateMovesToFrontRefreshesMetadataAndPreservesFavorite() {
        val original = listOf(entry("other", 3), entry("same", 2, true))
        val candidate = entry("  same\n", 5).copy(source = "LSP_TEXT", packageName = "new.source")
        val result = CaptureHistoryPolicy.record(original, candidate, true)
        assertEquals(listOf("same", "other"), result.map { it.text })
        assertTrue(result.first().favorite)
        assertEquals(5L, result.first().capturedAt)
        assertEquals("new.source", result.first().packageName)
        assertEquals("LSP_TEXT", result.first().source)
    }

    @Test fun textIdentityRemainsCaseSensitiveAndKeepsInternalWhitespace() {
        var entries = emptyList<CaptureHistoryEntry>()
        listOf("Word", "word", "two words", "two  words").forEach {
            entries = CaptureHistoryPolicy.record(entries, entry(it), true)
        }
        assertEquals(4, entries.size)
    }

    @Test fun historyIsBoundedAtTwoHundredAndEvictsOldestNonFavorite() {
        var entries = listOf(entry("favorite", 0, true))
        repeat(250) { index ->
            entries = CaptureHistoryPolicy.record(entries, entry("item-$index", index.toLong() + 1), true)
        }
        assertEquals(200, entries.size)
        assertEquals("item-249", entries.first().text)
        assertTrue(entries.any { it.text == "favorite" && it.favorite })
        assertFalse(entries.any { it.text == "item-0" })
        assertTrue(entries.any { it.text == "item-51" })
    }

    @Test fun allFavoritesAtCapacityRejectNewTextButAllowDuplicateRefresh() {
        val original = (1..200).map { entry("$it", it.toLong(), true) }
        assertSame(original, CaptureHistoryPolicy.record(original, entry("new"), true))
        val refreshed = CaptureHistoryPolicy.record(original, entry("100", 999), true)
        assertEquals(200, refreshed.size)
        assertEquals("100", refreshed.first().text)
        assertTrue(refreshed.all { it.favorite })
    }

    @Test fun favoriteToggleDoesNotReorderOrRestoreDeletedEntries() {
        val original = listOf(entry("first"), entry("second"))
        val favorites = CaptureHistoryPolicy.setFavorite(original, "second", true)
        assertEquals(listOf("first", "second"), favorites.map { it.text })
        assertTrue(favorites.last().favorite)
        assertFalse(CaptureHistoryPolicy.setFavorite(favorites, "second", false).last().favorite)
        assertEquals(original, CaptureHistoryPolicy.setFavorite(original, "missing", true))
    }

    @Test fun clearPreservesFavoritesAndDeleteCanRemoveAnExplicitFavorite() {
        val original = listOf(entry("first"), entry("saved", favorite = true), entry("third"))
        val cleared = CaptureHistoryPolicy.clearNonFavorites(original)
        assertEquals(listOf(entry("saved", favorite = true)), cleared)
        assertEquals(cleared, CaptureHistoryPolicy.clearNonFavorites(cleared))
        assertTrue(CaptureHistoryPolicy.delete(cleared, "saved").isEmpty())
        assertEquals(original, CaptureHistoryPolicy.delete(original, "missing"))
    }

    @Test fun searchMatchesTextOrPackageIgnoringCaseAndCombinesFavoriteFilter() {
        val original = listOf(entry("Hello 世界"), entry("Saved", favorite = true).copy(packageName = "org.saved.app"))
        assertEquals(listOf(original[0]), CaptureHistoryPolicy.search(original, " HELLO ", false))
        assertEquals(listOf(original[0]), CaptureHistoryPolicy.search(original, "世界", false))
        assertEquals(listOf(original[1]), CaptureHistoryPolicy.search(original, "ORG.SAVED", true))
        assertTrue(CaptureHistoryPolicy.search(original, "hello", true).isEmpty())
        assertEquals(original, CaptureHistoryPolicy.search(original, " ", false))
        assertTrue(CaptureHistoryPolicy.search(original, "missing", false).isEmpty())
    }

    @Test fun restoreSortsDeduplicatesRetainsFavoriteAndDropsInvalidText() {
        val restored = CaptureHistoryPolicy.restore(listOf(entry("same", 1, true), entry(" same ", 9),
            entry("newest", 10), entry(" "), entry("x".repeat(32_001))))
        assertEquals(listOf("newest", "same"), restored.map { it.text })
        assertTrue(restored.last().favorite)
        assertEquals(9L, restored.last().capturedAt)
    }

    @Test fun restoreEnforcesLimitWithoutDroppingOlderFavorite() {
        val disk = (1..250).map { entry("item-$it", it.toLong()) } + entry("old favorite", 0, true)
        val restored = CaptureHistoryPolicy.restore(disk)
        assertEquals(200, restored.size)
        assertEquals("item-250", restored.first().text)
        assertEquals("old favorite", restored.last().text)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidCapacityIsRejected() {
        CaptureHistoryPolicy.record(emptyList(), entry("text"), true, capacity = 0)
    }
}
