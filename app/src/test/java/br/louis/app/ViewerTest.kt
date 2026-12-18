package br.louis.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerTest {
    @Test fun centerWithLetterbox() {
        val (x, y) = mapPoint(100f, 200f, 200f, 400f, 100, 100)
        assertEquals(0.5f, x, 0.001f); assertEquals(0.5f, y, 0.001f)
    }

    @Test fun blackBarClampsToEdge() {
        val (_, y) = mapPoint(100f, 50f, 200f, 400f, 100, 100)
        assertEquals(0f, y, 0.001f)
    }
}
