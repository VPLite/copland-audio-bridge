package com.copland.audiobridge

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/** The line of the song, or what goes on, standing in the waves: 28 cells across the screen, not yet sung letters are 0 and 1. */
class Words {
    companion object {
        private const val CELLS = 28

        /** Half of the room the words take, as a share of the width: the shader keeps it free of waves. */
        fun half(text: String) = (text.take(Lyrics.WIDTH).length + 1) / 2f / CELLS
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val plain = Typeface.MONOSPACE
    private val bold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    fun draw(c: Canvas, w: Float, y: Float, text: String, reveal: Float, kick: Float, ink: Int, time: Float) {
        val line = text.take(Lyrics.WIDTH).uppercase()
        val cell = w / CELLS
        paint.typeface = plain
        paint.textSize = 100f
        paint.textSize = cell / paint.measureText("#") * 100f * (1f + 0.02f * kick) // only breathes, to stay readable
        val base = y - (paint.ascent() + paint.descent()) / 2
        val left = (w - line.length * cell) / 2
        val tick = (time * 12).toInt()
        for (i in line.indices) {
            val sung = i <= reveal * line.length
            paint.typeface = if (sung) bold else plain
            paint.color = if (sung) ink else Color.argb(140, Color.red(ink), Color.green(ink), Color.blue(ink))
            c.drawText((if (sung) line[i] else if ((i * 31 + tick * 17) % 7 > 3) '1' else '0').toString(), left + (i + 0.5f) * cell, base, paint)
        }
    }
}
