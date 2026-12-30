package com.copland.audiobridge

/** The tempo of the music, from the beats of its bass. */
class Tempo {
    var period = 0.5f // seconds of a beat
        private set
    var beats = 0
        private set
    private var average = 0f
    private var before = 0f
    private var since = 9f

    /** One frame; true on a beat. The distance of two beats is folded into 75 to 150 a minute and corrects the tempo slowly. */
    fun step(dt: Float, bass: Float): Boolean {
        average += (bass - average) * minOf(1f, dt * 0.8f)
        since += dt
        val beat = bass > 0.03f && bass > average * 1.25f && bass > before + 0.01f && since > 0.27f
        before = bass
        if (!beat) return false
        if (since < 1.1f) {
            val gap = if (since < 0.4f) since * 2 else if (since > 0.8f) since / 2 else since
            period += (gap - period) * 0.12f
            beats = minOf(99, beats + 1)
        } else {
            beats = 0
        }
        since = 0f
        return true
    }

    val bpm: Int get() = Math.round(60f / period)
    val known: Boolean get() = beats > 8
}
