package com.dpsmpx.dpmeta.app.screens

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpmeta.metrics.SourceError
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncRepairPromptTest {
    @Test fun diagnosticsFitInTheCliMessageAndCredentialsAreRedacted() {
        val secret = "gh" + "p_" + "X".repeat(36)
        val errors = List(12) {
            SourceError("worktree", "STATE_CONFLICT", "authorization: Bearer $secret\n" + "Данные ".repeat(100), Timestamp(1))
        }
        val text = SyncRepairPrompt.build("owner/project", errors)

        assertContains(text, "owner/project")
        assertContains(text, "worktree [STATE_CONFLICT]")
        assertContains(text, "Дополнительных сообщений: 7.")
        assertFalse(secret in text)
        assertTrue(text.length <= UserRequest.MAX_TEXT)
    }
}
