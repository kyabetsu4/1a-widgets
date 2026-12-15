package com.glancecanvas

import com.glancecanvas.engine.GlassSurfaceRenderer
import com.glancecanvas.engine.WidgetRadii
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetRadiiTest {
    @Test
    fun fromPxConvertsToDp() {
        val r = WidgetRadii.fromPx(outerPx = 84f, innerPx = 48f, density = 3f)
        assertEquals(WidgetRadii(28, 16), r)
    }

    @Test
    fun fromPxFallsBackWhenMissing() {
        val r = WidgetRadii.fromPx(null, null, 2.75f)
        assertEquals(WidgetRadii(24, 16), r)
    }

    @Test
    fun concentricRuleClampsAtZero() {
        val r = WidgetRadii(28, 16)
        assertEquals(20, r.concentric(8))
        assertEquals(12, r.concentric(16))
        assertEquals(0, r.concentric(40))
    }

    @Test
    fun rimBucketPicksNearestRadius() {
        assertEquals(28, GlassSurfaceRenderer.rimRadiusBucket(28))
        assertEquals(24, GlassSurfaceRenderer.rimRadiusBucket(25))
        assertEquals(32, GlassSurfaceRenderer.rimRadiusBucket(99))
        assertEquals(8, GlassSurfaceRenderer.rimRadiusBucket(2))
    }
}
