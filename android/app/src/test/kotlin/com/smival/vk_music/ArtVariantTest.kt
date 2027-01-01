package com.smival.vk_music

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ArtVariantTest {
    @Test fun newDrawingOnEachCycle() {
        val random = Random(17)
        var variant = ArtVariant(0, 42)
        val first = variant.next(random)
        variant = first
        for (expected in listOf(2, 3, 1)) {
            variant = variant.next(random)
            assertEquals(expected, variant.style)
        }
        assertEquals(1, first.style)
        assertNotEquals(first.seed, variant.seed)
    }
}
