package com.toruu7.openfilm.session

import android.graphics.Bitmap
import android.graphics.Gainmap
import androidx.annotation.RequiresApi
import com.toruu7.openfilm.engine.GlesFilmRenderer

/** Ultra HDR (JPEG_R) support: Android 14+ writes an Ultra HDR JPEG for any bitmap carrying a gain map. */
internal object UltraHdr {
    /**
     * Attaches a gain map rendered by [GlesFilmRenderer] (log2(gain) / log2(max ratio) per channel)
     * so that Bitmap.compress(JPEG) produces an Ultra HDR file. SDR viewers just show the base image.
     */
    @RequiresApi(34)
    fun attachGainMap(sdr: Bitmap, encodedGain: Bitmap) {
        val maxRatio = GlesFilmRenderer.GAIN_MAP_MAX_RATIO
        val gainmap = Gainmap(encodedGain).apply {
            setRatioMin(1f, 1f, 1f)
            setRatioMax(maxRatio, maxRatio, maxRatio)
            setGamma(1f, 1f, 1f)
            setEpsilonSdr(0f, 0f, 0f)
            setEpsilonHdr(0f, 0f, 0f)
            setMinDisplayRatioForHdrTransition(1f)
            setDisplayRatioForFullHdr(maxRatio)
        }
        sdr.gainmap = gainmap
    }
}
