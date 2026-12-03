package com.dpsmpx.dpai.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WorkspacePresentationTest {
    @Test fun everyPreviouslySavedPageStillOpensItsContent() {
        // Имена сохранённых страниц остаются строками и переживают перестройку навигации.
        val tabs = listOf("FILES", "AI", "CHANGES")
        val tools = listOf("CHECKS", "BUILD", "RUN", "DEPENDENCIES", "AUTOMATIONS")
        assertEquals(tabs, WorkspacePresentation.primary)
        assertEquals(tools, WorkspacePresentation.operations)
        for (tab in tabs) assertEquals(WorkspacePresentation.Place(tab), WorkspacePresentation.restore(tab))
        for (tool in tools) assertEquals(WorkspacePresentation.Place("FILES", tool), WorkspacePresentation.restore(tool))
        assertEquals("FILES", WorkspacePresentation.restore("removed-or-unknown").primary)
        assertNull(WorkspacePresentation.restore("removed-or-unknown").operation)
    }
}
