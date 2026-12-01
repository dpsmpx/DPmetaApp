package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProjectSyncRepairTest {
    @Test fun selectsLatestPopulatedChatRegardlessOfStorageOrder() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(112))
        val project = ids.next(IdKinds.PROJECT)
        val otherProject = ids.next(IdKinds.PROJECT)
        val available = ids.next(IdKinds.ACCOUNT)
        val removed = ids.next(IdKinds.ACCOUNT)
        fun chat(profile: com.dpsmpx.dpai.core.ids.AccountId, updated: Long, populated: Boolean,
                 location: com.dpsmpx.dpai.core.ids.ProjectId = project) = Conversation(
            ids.next(IdKinds.CORRELATION), profile, "test",
            if (populated) listOf(ChatEntry(ChatRole.USER, "проверить")) else emptyList(),
            location, updatedAt = updated)
        val old = chat(available, 100, true)
        val latest = chat(available, 500, true)
        val empty = chat(available, 900, false)
        val deletedProfile = chat(removed, 1000, true)
        val differentProject = chat(available, 1100, true, otherProject)

        assertEquals(latest, ProjectSyncRepair.preferredApiChat(
            listOf(latest, empty, old, deletedProfile, differentProject), project, setOf(available.value)))
        assertEquals(empty, ProjectSyncRepair.preferredApiChat(listOf(empty), project, setOf(available.value)))
        assertNull(ProjectSyncRepair.preferredApiChat(listOf(deletedProfile, differentProject), project, setOf(available.value)))
    }
}
