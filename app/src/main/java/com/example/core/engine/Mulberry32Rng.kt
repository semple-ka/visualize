package com.example.core.engine

/**
 * Deterministic 32-bit PRNG matching Mulberry32 specification.
 * Render and particle systems MUST use this instead of Math.random() or currentTimeMillis().
 */
class Mulberry32Rng(seed: Int) {
    var state: Int = seed
        private set

    fun nextFloat(): Float {
        state += 0x6D2B79F5
        var t = state
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        val unsigned = ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL)
        return unsigned.toFloat() / 4294967296.0f
    }

    fun nextRange(min: Float, max: Float): Float = min + (max - min) * nextFloat()

    fun restoreState(savedState: Int) {
        state = savedState
    }
}
