package dev.margbug.mydouyin.tv.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabletBrowseTest {
    @Test fun tabletRotationFitsMorePosterColumnsInLandscape() {
        assertEquals(1, tabletColumns(110.dp, 116.dp, 16.dp))
        assertEquals(4, tabletColumns(600.dp, 116.dp, 16.dp))
        assertEquals(6, tabletColumns(850.dp, 116.dp, 16.dp))
    }

    @Test fun scrollingIntoTheLastTwoRowsTriggersPagingWithoutFocus() {
        assertFalse(nearGridEnd(null, 40, 4))
        assertFalse(nearGridEnd(31, 40, 4))
        assertTrue(nearGridEnd(32, 40, 4))
        assertFalse(nearGridEnd(32, 60, 4))
        assertTrue(nearGridEnd(52, 60, 4))
    }
}
