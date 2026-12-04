package dev.margbug.mydouyin.tv.player

import dev.margbug.mydouyin.tv.core.InteractAction
import dev.margbug.mydouyin.tv.core.PlayActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchPlaybackTest {
    @Test
    fun swipeUpAdvancesAndSwipeDownGoesBack() {
        assertEquals(1, shortFeedSwipeStep(-92f, 40f))
        assertEquals(-1, shortFeedSwipeStep(92f, 40f))
        assertNull(shortFeedSwipeStep(-21f, 40f))
        assertNull(shortFeedSwipeStep(21f, 40f))
    }

    @Test
    fun seekingPreservesMillisecondsAndClampsToMediaBounds() {
        assertEquals(15_251L, touchSeekPosition(0.25f, 61_004L))
        assertEquals(0L, touchSeekPosition(-0.1f, 61_004L))
        assertEquals(61_004L, touchSeekPosition(1.1f, 61_004L))
    }

    @Test
    fun dramaWithoutInteractionsStillHasCleanScreenControl() {
        val buttons = shortFeedButtons(PlayActions(), clean = false)
        assertEquals(listOf("清屏"), buttons.map { it.label })
        assertEquals(listOf("显示信息"), shortFeedButtons(PlayActions(), clean = true).map { it.label })
    }

    @Test
    fun shortFeedShowsOnlySupportedInteractionsAndRetainsTheirSelection() {
        val actions = PlayActions(canLike = true, liked = true, likeCount = 27, canFollow = true)
        val buttons = shortFeedButtons(actions, clean = false).filter { it.action != null }
        assertEquals(listOf(InteractAction.LIKE, InteractAction.FOLLOW), buttons.map { it.action })
        assertEquals(listOf("点赞 27", "关注"), buttons.map { it.text })
        assertEquals(listOf(true, false), buttons.map { it.selected })
    }
}
