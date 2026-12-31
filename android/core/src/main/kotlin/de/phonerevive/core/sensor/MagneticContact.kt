package de.phonerevive.core.sensor

/**
 * Tür-/Fensterkontakt mit dem Magnetsensor (Kompass) des Handys: Ein kleiner Magnet an der Tür
 * verändert das Feld deutlich, wenn die Tür aufgeht. Nach dem Kalibrieren („Tür ist zu“) gilt
 * die Tür als offen, sobald das Feld um mehr als [thresholdUt] vom Ruhewert abweicht.
 * Mittelt über einige Messwerte und nutzt eine Hysterese gegen Flattern.
 */
class MagneticContact(var thresholdUt: Float = 15f, private val smoothing: Int = 5) {
    private var base: FloatArray? = null
    private val window = ArrayDeque<FloatArray>()
    var open = false; private set
    var deviation = 0f; private set
    val calibrated: Boolean get() = base != null

    /** Ruhewert setzen (Tür geschlossen); ohne Messwerte null. */
    fun calibrate(): FloatArray? = average()?.also { base = it.copyOf(); open = false; deviation = 0f }

    fun restore(values: FloatArray?) { base = values?.copyOf() }

    /** Neuer Messwert (x, y, z in µT). Gibt true zurück, wenn sich der Zustand geändert hat. */
    fun onSample(x: Float, y: Float, z: Float): Boolean {
        window.addLast(floatArrayOf(x, y, z))
        while (window.size > smoothing) window.removeFirst()
        val b = base ?: return false
        val a = average() ?: return false
        val dx = a[0] - b[0]; val dy = a[1] - b[1]; val dz = a[2] - b[2]
        deviation = Math.sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
        val now = if (open) deviation > thresholdUt * 0.6f else deviation > thresholdUt
        if (now == open) return false
        open = now
        return true
    }

    private fun average(): FloatArray? {
        if (window.isEmpty()) return null
        val s = FloatArray(3)
        for (v in window) { s[0] += v[0]; s[1] += v[1]; s[2] += v[2] }
        return floatArrayOf(s[0] / window.size, s[1] / window.size, s[2] / window.size)
    }
}
