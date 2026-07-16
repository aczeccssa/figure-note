package com.lestere.figurenote.core.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CapabilityContractTest {
    @Test
    fun okioDigestIsDeterministicAndLowercaseHex() {
        val digest = OkioContentDigest.sha256("Figure Note")

        assertEquals(64, digest.length)
        assertFalse(digest.any { it !in '0'..'9' && it !in 'a'..'f' })
        assertEquals(digest, OkioContentDigest.sha256("Figure Note"))
    }

    @Test
    fun fallbackGlassPreservesSharedMaterialContract() {
        val renderer: GlassRenderer = FallbackGlassRenderer

        assertEquals(GlassQuality.TranslucentBorder, renderer.quality)
        assertFalse(renderer.supportsLiveRefraction)
    }
}
