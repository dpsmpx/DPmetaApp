package com.dpsmpx.dpmeta.app.ui

import com.dpsmpx.dpmeta.app.screens.Screens.Section
import kotlin.test.Test
import kotlin.test.assertEquals

class PultNavigationTest {
    @Test
    fun restoresExistingFormatAcrossTabsIgnoringDamagedEntries() {
        val rows = listOf(
            "DEV\u0002card\u0001repo", "SUMMARY\u0002feed", "DEV\u0002pull\u0001repo\u0001bad",
            "DEV\u0002doc\u0001repo\u0001a/b.md\u0001", "UNKNOWN\u0002journal", "MORE",
            "SUMMARY\u0002feed", "DEV\u0002pull\u0001repo\u00017",
        )
        assertEquals(
            mapOf(
                Section.DEV to listOf(Nav.Card("repo"), Nav.Doc("repo", "a/b.md", null), Nav.Pull("repo", 7)),
                Section.SUMMARY to listOf(Nav.Feed, Nav.Feed),
            ),
            restoreStacks(rows),
        )
    }

    @Test
    fun preservesAllRoutesAndOptionalFields() {
        val routes = listOf(
            Nav.Card("x"), Nav.WorkspaceCard("id"), Nav.Dir("x", ""), Nav.Doc("x", "док.md", "глава"),
            Nav.Feed, Nav.Pull("x", 42), Nav.Journal, Nav.SyncReport(null), Nav.SyncReport("x"),
            Nav.Branch("x", "topic/a"), Nav.Edit("x", "a"), Nav.Brief("x", null), Nav.Ask(null, null),
            Nav.Ask("x", "a"), Nav.Commands,
        )
        assertEquals(routes, routes.mapNotNull { Nav.decode(Nav.encode(it)) })
    }

    @Test
    fun calculatesLabelsOnlyAfterExcludingSyncedFiles() {
        val synced = listOf("Readme" to "README.md")
        assertEquals(
            listOf("README.md" to "docs/README.md", "a/log" to "a/log", "b/log" to "b/log"),
            extraDocuments(listOf("docs/README.md", "a/log", "README.md", "b/log"), synced),
        )
        assertEquals(emptyList(), extraDocuments(emptyList(), synced))
    }
}
