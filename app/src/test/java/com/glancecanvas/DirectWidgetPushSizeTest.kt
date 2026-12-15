package com.glancecanvas

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.glancecanvas.widget.DirectWidgetPush
import org.junit.Assert.assertEquals
import org.junit.Test

class DirectWidgetPushSizeTest {

    // Mirrors DynamicCanvasWidget's SizeMode.Responsive sizes.
    private val declared = listOf(
        DpSize(40.dp, 40.dp),
        DpSize(210.dp, 40.dp),
        DpSize(110.dp, 110.dp),
        DpSize(210.dp, 110.dp),
        DpSize(210.dp, 210.dp)
    )

    @Test
    fun picksLargestDeclaredSizeThatFits() {
        assertEquals(DpSize(110.dp, 110.dp), DirectWidgetPush.pickResponsiveSize(DpSize(180.dp, 184.dp), declared))
        assertEquals(DpSize(210.dp, 110.dp), DirectWidgetPush.pickResponsiveSize(DpSize(360.dp, 184.dp), declared))
        assertEquals(DpSize(210.dp, 210.dp), DirectWidgetPush.pickResponsiveSize(DpSize(360.dp, 380.dp), declared))
        assertEquals(DpSize(210.dp, 40.dp), DirectWidgetPush.pickResponsiveSize(DpSize(360.dp, 80.dp), declared))
        assertEquals(DpSize(40.dp, 40.dp), DirectWidgetPush.pickResponsiveSize(DpSize(80.dp, 80.dp), declared))
    }

    @Test
    fun fallsBackToSmallestDeclaredSizeWhenNothingFits() {
        assertEquals(DpSize(40.dp, 40.dp), DirectWidgetPush.pickResponsiveSize(DpSize(30.dp, 30.dp), declared))
    }
}
