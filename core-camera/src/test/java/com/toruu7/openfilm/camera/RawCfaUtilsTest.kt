package com.toruu7.openfilm.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RawCfaUtilsTest {
    // Distinct per-position values so any misplacement shows up: (0,0)=10, (1,0)=20, (0,1)=30, (1,1)=40
    private val positional = floatArrayOf(10f, 20f, 30f, 40f)

    @Test
    fun rggbIsAlreadyChannelOrdered() {
        assertArrayEquals(floatArrayOf(10f, 20f, 30f, 40f), positionalBlackLevelsToChannelOrder(positional, 0), 0f)
    }

    @Test
    fun grbgMovesRedToFront() {
        // GRBG: (0,0)=Gr, (1,0)=R, (0,1)=B, (1,1)=Gb -> R,Gr,Gb,B = 20,10,40,30
        assertArrayEquals(floatArrayOf(20f, 10f, 40f, 30f), positionalBlackLevelsToChannelOrder(positional, 1), 0f)
    }

    @Test
    fun gbrgAndBggrAreReordered() {
        // GBRG: (0,0)=Gb, (1,0)=B, (0,1)=R, (1,1)=Gr -> 30,40,10,20
        assertArrayEquals(floatArrayOf(30f, 40f, 10f, 20f), positionalBlackLevelsToChannelOrder(positional, 2), 0f)
        // BGGR: (0,0)=B, (1,0)=Gb, (0,1)=Gr, (1,1)=R -> 40,30,20,10
        assertArrayEquals(floatArrayOf(40f, 30f, 20f, 10f), positionalBlackLevelsToChannelOrder(positional, 3), 0f)
    }

    @Test
    fun nonBayerArrangementsPassThrough() {
        assertArrayEquals(positional, positionalBlackLevelsToChannelOrder(positional, 5), 0f)
    }
}
