package com.inkcraft.onyx.model

/**
 * Pure JVM-testable state & ordering helper for Library Bulk Management
 * (ordered multi-selection `1, 2, 3...`, Select All/Deselect All, Merge reordering, and titles).
 */
object BulkNotebookPlanner {

    /**
     * Toggles [notebookId] inside an ordered [LinkedHashSet].
     * Returns `true` if now selected, `false` if deselected.
     */
    fun toggleSelection(selected: LinkedHashSet<String>, notebookId: String): Boolean {
        return if (selected.contains(notebookId)) {
            selected.remove(notebookId)
            false
        } else {
            selected.add(notebookId)
            true
        }
    }

    /**
     * Returns the 1-based selection index (`1..N`) for [notebookId], or `0` if not selected.
     */
    fun selectionOrderNumber(selected: LinkedHashSet<String>, notebookId: String): Int {
        if (!selected.contains(notebookId)) return 0
        var idx = 1
        for (id in selected) {
            if (id == notebookId) return idx
            idx++
        }
        return 0
    }

    /**
     * Returns `true` when [visibleIds] is non-empty and every visible notebook is selected.
     */
    fun isAllVisibleSelected(selected: Set<String>, visibleIds: List<String>): Boolean {
        return visibleIds.isNotEmpty() && visibleIds.all { it in selected }
    }

    /**
     * Toggles Select All / Deselect All for [visibleIds] in-place.
     * Returns `true` if visible notebooks were selected, `false` if deselected.
     */
    fun toggleSelectAllVisible(selected: LinkedHashSet<String>, visibleIds: List<String>): Boolean {
        if (visibleIds.isEmpty()) return false
        return if (isAllVisibleSelected(selected, visibleIds)) {
            selected.removeAll(visibleIds.toSet())
            false
        } else {
            for (id in visibleIds) {
                selected.add(id)
            }
            true
        }
    }

    /**
     * Moves item at [fromIndex] by [delta] (`-1` up, `+1` down) inside [orderedIds].
     */
    fun moveOrderItem(orderedIds: MutableList<String>, fromIndex: Int, delta: Int): Boolean {
        val toIndex = fromIndex + delta
        if (fromIndex !in orderedIds.indices || toIndex !in orderedIds.indices || fromIndex == toIndex) {
            return false
        }
        val item = orderedIds.removeAt(fromIndex)
        orderedIds.add(toIndex, item)
        return true
    }

    /**
     * Suggests a clean default title for merging two or more notebooks.
     */
    fun suggestMergedTitle(titles: List<String>): String {
        val cleaned = titles.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return "Merged Notebook"
        val first = cleaned.first()
        if (cleaned.size == 1) return first
        // If all titles share a meaningful word prefix (e.g. "Signals Lecture 1", "Signals Lecture 2"), use it!
        val firstWords = first.split(Regex("\\s+"))
        var commonWordCount = firstWords.size
        for (i in 1 until cleaned.size) {
            val words = cleaned[i].split(Regex("\\s+"))
            var match = 0
            while (match < commonWordCount && match < words.size && firstWords[match].equals(words[match], ignoreCase = true)) {
                match++
            }
            commonWordCount = match
        }
        if (commonWordCount >= 1) {
            val prefix = firstWords.take(commonWordCount).joinToString(" ").trimEnd('-', '_', ':', '.', ' ')
            if (prefix.length >= 3) {
                return "$prefix (Merged)"
            }
        }
        return "$first (Merged)"
    }

    /**
     * Produces a crisp status summary for the bottom bulk action bar.
     */
    fun formatSelectionHeader(selectedCount: Int, totalPages: Int): String {
        if (selectedCount <= 0) return "Tap notebooks to select"
        val nbWord = if (selectedCount == 1) "1 notebook" else "$selectedCount notebooks"
        val pgWord = if (totalPages == 1) "1 page" else "$totalPages pages"
        return "$nbWord  •  $pgWord"
    }
}
