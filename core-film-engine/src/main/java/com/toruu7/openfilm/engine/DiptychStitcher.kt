package com.toruu7.openfilm.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stitches two developed 4:3 frames side-by-side into a classic Half-Frame Diptych with a dark film divider.
 */
object DiptychStitcher {
    fun stitchSideBySide(leftFrame: Bitmap, rightFrame: Bitmap): Bitmap {
        val targetH = min(leftFrame.height, rightFrame.height)
        val targetW = (targetH * 0.75f).roundToInt() // Vertical 3:4 half-frame proportion
        val divider = maxOf(12, (targetW * 0.045f).roundToInt())
        val outerBorder = maxOf(10, (targetW * 0.028f).roundToInt())

        val outW = outerBorder * 2 + targetW * 2 + divider
        val outH = outerBorder * 2 + targetH
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFF0E0D0C.toInt())

        val leftDst = Rect(outerBorder, outerBorder, outerBorder + targetW, outerBorder + targetH)
        val rightDst = Rect(
            outerBorder + targetW + divider,
            outerBorder,
            outerBorder + targetW * 2 + divider,
            outerBorder + targetH
        )
        canvas.drawBitmap(leftFrame, centerCropRect(leftFrame, targetW.toFloat() / targetH), leftDst, null)
        canvas.drawBitmap(rightFrame, centerCropRect(rightFrame, targetW.toFloat() / targetH), rightDst, null)
        return out
    }

    private fun centerCropRect(bmp: Bitmap, targetAspect: Float): Rect {
        val curAspect = bmp.width.toFloat() / maxOf(1, bmp.height)
        return if (curAspect > targetAspect) {
            val w = (bmp.height * targetAspect).roundToInt()
            val x = (bmp.width - w) / 2
            Rect(x, 0, x + w, bmp.height)
        } else {
            val h = (bmp.width / targetAspect).roundToInt()
            val y = (bmp.height - h) / 2
            Rect(0, y, bmp.width, y + h)
        }
    }
}
