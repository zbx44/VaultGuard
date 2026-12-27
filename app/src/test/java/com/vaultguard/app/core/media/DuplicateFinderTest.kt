package com.vaultguard.app.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateFinderTest {

    private fun hashWithBits(bitCount: Int): String =
        "%016x".format((1L shl bitCount) - 1L)

    @Test
    fun exactSha256DuplicatesGroupEvenWithoutPerceptualHash() {
        val groups = DuplicateFinder.group(
            listOf(
                ImageDigest("a", sha256 = "same", perceptualHash = ""),
                ImageDigest("b", sha256 = "same", perceptualHash = ""),
                ImageDigest("c", sha256 = "other", perceptualHash = "")
            )
        )
        assertEquals(1, groups.size)
        assertEquals(setOf("a", "b"), groups.first().ids.toSet())
        assertTrue(groups.first().exact)
    }

    @Test
    fun nearDuplicatesWithinThresholdAreGrouped() {
        // a=0x0000..., b 只差 2 位，c 差 16 位（阈值 8 视为不同）
        val a = hashWithBits(0)
        val b = hashWithBits(2)
        val c = hashWithBits(16)
        val groups = DuplicateFinder.group(
            listOf(
                ImageDigest("a", "h1", a),
                ImageDigest("b", "h2", b),
                ImageDigest("c", "h3", c)
            ),
            threshold = 8
        )
        assertEquals(1, groups.size)
        assertEquals(setOf("a", "b"), groups.first().ids.toSet())
        assertFalse(groups.first().exact)
        assertEquals(2, groups.first().minDistance)
    }

    @Test
    fun emptyPerceptualHashesNeverMatchAndSingleItemsIgnored() {
        val groups = DuplicateFinder.group(
            listOf(
                ImageDigest("a", "h1", ""),
                ImageDigest("b", "h2", ""),
                ImageDigest("c", "h3", hashWithBits(0))
            )
        )
        assertTrue(groups.isEmpty())
        assertEquals(65, DuplicateFinder.hammingHex("", "0000000000000000"))
        assertEquals(64, DuplicateFinder.hammingHex("ffffffffffffffff", "0000000000000000"))
    }

    @Test
    fun thresholdIsInclusiveAndTransitiveChainsMerge() {
        // a-b 距离 4，b-c 距离 4，a-c 距离 8 → 阈值 8 时三张合并为一组
        val groups = DuplicateFinder.group(
            listOf(
                ImageDigest("a", "1", "0000000000000000"),
                ImageDigest("b", "2", "000000000000000f"),
                ImageDigest("c", "3", "00000000000000ff")
            ),
            threshold = 8
        )
        assertEquals(1, groups.size)
        assertEquals(setOf("a", "b", "c"), groups.first().ids.toSet())
    }
}
