package com.dpsmpx.dpai.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ApiChatAccessTest {
    @Test fun fileAndProcessCapabilitiesApplyToDirectAndCatalogRoutes() {
        assertFalse(ApiChatAccess.TEXT.tool("read_file"))
        assertFalse(ApiChatAccess.TEXT.automation("context.task"))
        assertFalse(ApiChatAccess.TEXT.automation("development.cpp_dependencies"))
        for (access in listOf(ApiChatAccess.READ, ApiChatAccess.EDIT)) {
            assertTrue(access.tool("read_file"))
            assertTrue(access.automation("development.android_manifest"))
            assertTrue(access.automation("development.cpp_dependencies"))
            assertTrue(access.tool("run_automation"))
            assertFalse(access.tool("run_profile"))
            assertFalse(access.tool("run_workflow"))
            assertFalse(access.tool("get_change_history"))
            assertFalse(access.automation("development.diff"))
            assertFalse(access.automation("manual.build"))
            assertFalse(access.automation("environment.command"))
            assertFalse(access.automation("environment.probe"))
        }
        for (tool in ApiChatAccess.edits) {
            assertFalse(ApiChatAccess.READ.tool(tool))
            assertTrue(ApiChatAccess.EDIT.tool(tool))
        }
        assertTrue(ApiChatAccess.CONFIRM.tool("run_workflow"))
        assertTrue(ApiChatAccess.AUTOMATIC.automation("environment.probe"))
        assertFalse(ApiChatAccess.AUTOMATIC.automation("development.new_command"))
        assertFalse(ApiChatAccess.CONFIRM.tool("get_symbol_context"))
        assertTrue(ApiChatAccess.FULL.tool("get_symbol_context"))
    }

    @Test fun shellAndGitHistoryUseTheSameCommandGateAndResetOnRebinding() {
        for (mode in ApiChatAccess.entries) {
            assertEquals(mode.commands, mode.tool("run_command"))
            assertEquals(mode.commands, mode.automation("environment.command"))
            assertEquals(mode.commands, mode.tool("get_change_history"))
            assertEquals(mode.commands, mode.automation("context.history"))
            assertEquals(if (mode.commands) ApiChatAccess.CONFIRM else mode, mode.afterProjectChange())
        }
    }

    @Test fun projectDiscoveryAndNetworkRespectTheActiveScope() {
        for (access in ApiChatAccess.entries) {
            for (name in ChatProjectTools.names) assertEquals(access.commands, access.tool(name))
            assertTrue(ChatProjectTools.tools(access.commands, restricted = true, github = true).isEmpty())
            if (!access.commands) assertTrue(ChatProjectTools.tools(false, restricted = false, github = true).isEmpty())
        }
        assertEquals(listOf("list_projects"), ChatProjectTools.tools(true, false, false).map { it.name })
        assertEquals(setOf("list_projects", "get_github_status", "fetch_github"),
            ChatProjectTools.tools(true, false, true).map { it.name }.toSet())
    }

    @Test fun onlyRevocationCanInterruptAndCannotTargetAnotherTurn() {
        val active = com.dpsmpx.dpai.providers.Cancel()
        for (mode in ApiChatAccess.entries) {
            assertEquals(mode != ApiChatAccess.FULL, mode.canApply(null, null))
            assertEquals(mode == ApiChatAccess.TEXT, mode.canApply(active, active))
            assertFalse(mode.canApply(active, null))
            assertFalse(mode.canApply(null, active))
            assertFalse(mode.canApply(active, com.dpsmpx.dpai.providers.Cancel()))
        }
    }

    @Test fun storedModeIsBoundToProjectAndCannotIssueFullAccess() {
        assertEquals(ApiChatAccess.READ, ApiChatAccess.stored("read:project-a", "project-a"))
        assertEquals(ApiChatAccess.CONFIRM, ApiChatAccess.stored(null, "project-a"))
        assertEquals(ApiChatAccess.TEXT, ApiChatAccess.stored("automatic:project-a", "project-b"))
        assertEquals(ApiChatAccess.TEXT, ApiChatAccess.stored("full:project-a", "project-a"))
        assertNotEquals(ApiChatAccess.READ.scope("evidence"), ApiChatAccess.FULL.scope("evidence"))
    }
}
