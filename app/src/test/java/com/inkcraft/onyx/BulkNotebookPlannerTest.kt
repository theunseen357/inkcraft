package com.inkcraft.onyx

import com.inkcraft.onyx.model.BulkNotebookPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkNotebookPlannerTest {

    @Test
    fun tracksOrderedSelectionNumbersAcrossToggles() {
        val sel = LinkedHashSet<String>()
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-a"))
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-b"))
        assertTrue(BulkNotebookPlanner.toggleSelection(sel, "nb-c"))

        assertEquals(1, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-a"))
        assertEquals(2, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-b"))
        assertEquals(3, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-c"))
        assertEquals(0, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-missing"))

        // Deselecting #2 shifts #3 cleanly to #2
        assertFalse(BulkNotebookPlanner.toggleSelection(sel, "nb-b"))
        assertEquals(1, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-a"))
        assertEquals(0, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-b"))
        assertEquals(2, BulkNotebookPlanner.selectionOrderNumber(sel, "nb-c"))
    }

    @Test
    fun togglesSelectAllAndDeselectAllForVisibleNotebooks() {
        val sel = LinkedHashSet<String>()
        val visible = listOf("n1", "n2", "n3")
        assertFalse(BulkNotebookPlanner.isAllVisibleSelected(sel, visible))

        assertTrue(BulkNotebookPlanner.toggleSelectAllVisible(sel, visible))
        assertTrue(BulkNotebookPlanner.isAllVisibleSelected(sel, visible))
        assertEquals(listOf("n1", "n2", "n3"), sel.toList())

        assertFalse(BulkNotebookPlanner.toggleSelectAllVisible(sel, visible))
        assertTrue(sel.isEmpty())
    }

    @Test
    fun reordersMergeItemsSafelyWithinBounds() {
        val ids = mutableListOf("lec1", "lec2", "lec3")
        assertFalse(BulkNotebookPlanner.moveOrderItem(ids, 0, -1))
        assertFalse(BulkNotebookPlanner.moveOrderItem(ids, 2, +1))

        assertTrue(BulkNotebookPlanner.moveOrderItem(ids, 2, -1))
        assertEquals(listOf("lec1", "lec3", "lec2"), ids)

        assertTrue(BulkNotebookPlanner.moveOrderItem(ids, 0, +1))
        assertEquals(listOf("lec3", "lec1", "lec2"), ids)
    }

    @Test
    fun suggestsCleanMergedTitlesUsingCommonPrefixOrFirstTitle() {
        assertEquals(
            "Signals Lecture (Merged)",
            BulkNotebookPlanner.suggestMergedTitle(listOf("Signals Lecture 1", "Signals Lecture 2", "Signals Lecture 3")),
        )
        assertEquals(
            "Circuits (Merged)",
            BulkNotebookPlanner.suggestMergedTitle(listOf("Circuits", "Magnetics")),
        )
        assertEquals(
            "Merged Notebook",
            BulkNotebookPlanner.suggestMergedTitle(emptyList()),
        )
    }

    @Test
    fun formatsBulkSelectionHeaderCrisply() {
        assertEquals("Tap notebooks to select", BulkNotebookPlanner.formatSelectionHeader(0, 0))
        assertEquals("1 notebook  •  1 page", BulkNotebookPlanner.formatSelectionHeader(1, 1))
        assertEquals("4 notebooks  •  182 pages", BulkNotebookPlanner.formatSelectionHeader(4, 182))
    }
}
