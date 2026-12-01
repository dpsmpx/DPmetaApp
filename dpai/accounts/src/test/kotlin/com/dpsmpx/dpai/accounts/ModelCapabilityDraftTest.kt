package com.dpsmpx.dpai.accounts

import com.dpsmpx.dpai.core.measure.Measure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModelCapabilityDraftTest {
    private val caps = ModelCapabilities(
        binding = "a".repeat(64),
        roles = setOf(ModelRole.IMPLEMENTER),
        contextTokens = Measure.observed(32000L),
        tools = Measure.observed(setOf("read_file")),
        verified = listOf(ModelVerification("b".repeat(64), 3, true)),
        specializations = setOf("Kotlin"),
    )

    @Test fun unchangedDraftPreservesObservationsAndEvidence() {
        assertEquals(caps, ModelCapabilityDraft.from(caps).applyTo(caps))
    }

    @Test fun manualValuesAreEstimatesAndDoNotModifyEvidence() {
        val edited = ModelCapabilityDraft.from(caps).copy(contextTokens = 64000L, code = true,
            availability = ModelAvailability.AVAILABLE, roles = setOf(ModelRole.REVIEWER)).applyTo(caps)
        assertEquals(Measure.estimated(64000L), edited.contextTokens)
        assertEquals(Measure.estimated(true), edited.code)
        assertEquals(Measure.estimated(ModelAvailability.AVAILABLE), edited.availability)
        assertEquals(caps.verified, edited.verified)
        assertEquals(caps.specializations, edited.specializations)
        assertEquals(caps.binding, edited.binding)
        assertEquals(caps.tools, edited.tools)
    }

    @Test fun unknownAndKnownEmptyToolsRemainDistinct() {
        val blank = ModelCapabilityDraft.from(caps).copy(tools = null).applyTo(caps)
        assertEquals(null, blank.tools.orNull())
        val empty = ModelCapabilityDraft.from(blank).copy(tools = emptySet()).applyTo(blank)
        assertEquals(Measure.estimated(emptySet<String>()), empty.tools)
    }

    @Test fun invalidManualValuesCannotCreateCapabilities() {
        assertFailsWith<IllegalArgumentException> { ModelCapabilityDraft.from(caps).copy(maximumComplexity = 6).applyTo(caps) }
        assertFailsWith<IllegalArgumentException> { ModelCapabilityDraft.from(caps).copy(contextTokens = 0).applyTo(caps) }
        assertFailsWith<IllegalArgumentException> { ModelCapabilityDraft.from(caps).copy(tools = setOf("invalid name")).applyTo(caps) }
    }
}
