package com.hyperboom.core

/** Pure in-memory rules; text is the identity, including across source applications. */
data class CaptureHistoryEntry(
    val text: String,
    val capturedAt: Long,
    val source: String,
    val packageName: String?,
    val favorite: Boolean = false,
)

object CaptureHistoryPolicy {
    const val CAPACITY = 200
    const val MAX_TEXT_LENGTH = 32_000

    fun eligible(text: String): Boolean = text.isNotBlank() && text.length <= MAX_TEXT_LENGTH

    /** Newest first. Favorites count towards the bound and are never silently evicted. */
    fun record(
        entries: List<CaptureHistoryEntry>,
        candidate: CaptureHistoryEntry,
        enabled: Boolean,
        capacity: Int = CAPACITY,
    ): List<CaptureHistoryEntry> {
        require(capacity > 0)
        if (!enabled || !eligible(candidate.text)) return entries
        val text = candidate.text.trim()
        val previous = entries.firstOrNull { it.text == text }
        val remaining = entries.filterNot { it.text == text }.toMutableList()
        if (remaining.size >= capacity) {
            val oldestUnpinned = remaining.indexOfLast { !it.favorite }
            if (oldestUnpinned < 0) return entries
            remaining.removeAt(oldestUnpinned)
        }
        return (listOf(candidate.copy(text = text, favorite = previous?.favorite ?: false)) + remaining)
            .take(capacity)
    }

    /** Validate disk data too; merge duplicate favorites before enforcing the bound. */
    fun restore(entries: List<CaptureHistoryEntry>): List<CaptureHistoryEntry> {
        val unique = entries.filter { eligible(it.text) }
            .map { it.copy(text = it.text.trim()) }
            .groupBy { it.text }
            .values.map { duplicates ->
                duplicates.maxBy { it.capturedAt }.copy(favorite = duplicates.any { it.favorite })
            }.sortedByDescending { it.capturedAt }
        val favorites = unique.filter { it.favorite }.take(CAPACITY).mapTo(hashSetOf()) { it.text }
        val allowedHistory = CAPACITY - favorites.size
        val recent = unique.filterNot { it.favorite }.take(allowedHistory).mapTo(hashSetOf()) { it.text }
        return unique.filter { it.text in favorites || it.text in recent }
    }

    fun setFavorite(entries: List<CaptureHistoryEntry>, text: String, favorite: Boolean) =
        entries.map { if (it.text == text) it.copy(favorite = favorite) else it }

    fun delete(entries: List<CaptureHistoryEntry>, text: String) = entries.filterNot { it.text == text }

    fun clearNonFavorites(entries: List<CaptureHistoryEntry>) = entries.filter { it.favorite }

    fun search(entries: List<CaptureHistoryEntry>, query: String, favoritesOnly: Boolean): List<CaptureHistoryEntry> {
        val needle = query.trim()
        return entries.filter {
            (!favoritesOnly || it.favorite) &&
                (needle.isEmpty() || it.text.contains(needle, ignoreCase = true) ||
                    it.packageName.orEmpty().contains(needle, ignoreCase = true))
        }
    }
}
