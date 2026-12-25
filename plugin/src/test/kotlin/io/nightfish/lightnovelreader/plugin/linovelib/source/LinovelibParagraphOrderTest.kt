package io.nightfish.lightnovelreader.plugin.linovelib.source

import org.junit.Assert.assertEquals
import org.junit.Test

class LinovelibParagraphOrderTest {
    @Test
    fun restoreReversesWebsiteShuffleAfterFirstTwentyParagraphs() {
        val shuffled = (0..19).toList() + listOf(23, 21, 20, 27, 29, 26, 28, 24, 25, 22)

        val restored = LinovelibParagraphOrder.restore("61960", shuffled)

        assertEquals((0..29).toList(), restored)
    }

    @Test
    fun restoreMatchesObservedVisiblePositionsForRealChapters() {
        // 2026-12-24 实际网页可见位置对照（1-based: 原始响应段号 -> 网页可见段号）。
        val chapter248947 = LinovelibParagraphOrder.restore("248947", (1..76).toList())
        listOf(
            19 to 19, 21 to 36, 22 to 34, 23 to 42, 24 to 50,
            25 to 67, 27 to 45, 28 to 43, 29 to 24, 30 to 62,
            31 to 60, 32 to 25, 33 to 52, 34 to 71, 35 to 48,
            36 to 51, 37 to 76, 38 to 27, 39 to 32, 40 to 33
        ).forEach { (source, visible) ->
            assertEquals("chapter 248947 visible #$visible", source, chapter248947[visible - 1])
        }

        val chapter169311 = LinovelibParagraphOrder.restore("169311", (1..118).toList())
        listOf(
            1 to 1, 2 to 2, 3 to 3, 19 to 19, 20 to 20,
            21 to 79, 22 to 26, 23 to 63, 24 to 73, 25 to 47
        ).forEach { (source, visible) ->
            assertEquals("chapter 169311 visible #$visible", source, chapter169311[visible - 1])
        }
    }

    @Test
    fun restoreKeepsShortChaptersUnchanged() {
        val paragraphs = (0..19).toList()

        assertEquals(paragraphs, LinovelibParagraphOrder.restore("61960", paragraphs))
    }
}
