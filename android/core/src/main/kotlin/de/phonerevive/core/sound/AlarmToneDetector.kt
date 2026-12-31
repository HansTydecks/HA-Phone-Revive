package de.phonerevive.core.sound

/**
 * Erkennt das Signal von Rauch- und CO-Meldern ohne KI: ein schmalbandiger Ton zwischen 2,5 und
 * 4 kHz im genormten Takt.
 *  - Rauch (ISO 8201 „T3“): 3 × 0,5 s Ton mit 0,5 s Pause, dann 1,5 s Pause.
 *  - CO („T4“): 4 × 0,1 s Ton mit 0,1 s Pause, dann ca. 5 s Pause.
 *
 * Rechnet in 20-ms-Blöcken mit Goertzel-Filtern; das ist leicht genug für jedes alte Gerät.
 */
class AlarmToneDetector(private val sampleRate: Int = 16000) {
    enum class Kind { SMOKE, CO }

    private val frameLen = sampleRate / 50 // 20 ms
    private val frameMs = 20
    // 2,5–4 kHz in 25-Hz-Schritten: bei 20 ms Blocklänge liegt jeder Ton höchstens 12,5 Hz neben einem Filter
    private val freqs = (100..160).map { it * 25.0 }
    private val coeffs = freqs.map { 2 * Math.cos(2 * Math.PI * it / sampleRate) }.toDoubleArray()
    private val frame = DoubleArray(frameLen)
    private var fill = 0

    /** Mindestpegel des Tons (Anteil an Vollaussteuerung, ca. -50 dBFS). */
    var minAmplitude = 0.003

    // Pulsverfolgung
    private var toneOn = false
    private var runMs = 0
    private var timeMs = 0L
    private val pulses = ArrayDeque<Pair<Long, Int>>() // Startzeit, Dauer

    /** Zuletzt erkannte Alarme mit Zeitpunkt (ms seit Start), zum Halten des Zustands. */
    var lastSmokeMs = Long.MIN_VALUE / 2; private set
    var lastCoMs = Long.MIN_VALUE / 2; private set
    val nowMs: Long get() = timeMs

    /** Verarbeitet 16-Bit-PCM (little endian). Gibt neu erkannte Alarme zurück. */
    fun feed(pcm: ByteArray, len: Int): List<Kind> {
        var out: MutableList<Kind>? = null
        var i = 0
        while (i + 1 < len) {
            frame[fill++] = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort() / 32768.0
            i += 2
            if (fill == frameLen) {
                fill = 0
                val k = onFrame(isTone())
                if (k != null) (out ?: ArrayList<Kind>().also { out = it }) += k
            }
        }
        return out ?: emptyList()
    }

    fun feedSamples(s: ShortArray): List<Kind> {
        val b = ByteArray(s.size * 2)
        for (j in s.indices) { b[2 * j] = (s[j].toInt() and 0xFF).toByte(); b[2 * j + 1] = (s[j].toInt() shr 8).toByte() }
        return feed(b, b.size)
    }

    /** Ein Block gilt als Ton, wenn der stärkste Goertzel-Bin den Großteil der Energie trägt. */
    private fun isTone(): Boolean {
        var energy = 0.0
        for (v in frame) energy += v * v
        val rms = Math.sqrt(energy / frameLen)
        if (rms < minAmplitude) return false
        var best = 0.0
        for (c in coeffs) {
            var s1 = 0.0; var s2 = 0.0
            for (v in frame) { val s0 = v + c * s1 - s2; s2 = s1; s1 = s0 }
            val p = s1 * s1 + s2 * s2 - c * s1 * s2
            if (p > best) best = p
        }
        // Reiner Sinus: p ≈ (N/2)² · A²/… → normiert ergibt das ≈ 1. Rauschen/Sprache liegen weit darunter.
        val ratio = best * 2 / (frameLen * energy)
        return ratio > 0.45
    }

    private fun onFrame(tone: Boolean): Kind? {
        timeMs += frameMs
        var found: Kind? = null
        if (tone == toneOn) runMs += frameMs
        else {
            if (toneOn) {
                // Puls beendet
                pulses.addLast((timeMs - runMs) to runMs)
                while (pulses.isNotEmpty() && timeMs - pulses.first().first > 16_000) pulses.removeFirst()
                found = classify()
            }
            toneOn = tone; runMs = frameMs
        }
        // Dauerton (z. B. Wasserkocher-Pfeife, Testton) ist kein Melder-Takt
        if (toneOn && runMs > 1500) pulses.clear()
        return found
    }

    private fun classify(): Kind? {
        val list = pulses.toList()
        // CO: Gruppen aus ≥ 4 kurzen Pulsen mit kurzen Lücken, zwei Gruppen innerhalb 16 s
        val shortIdx = list.indices.filter { list[it].second in 60..200 }
        var groups = 0
        var run = 0
        var prevEnd = Long.MIN_VALUE
        for (idx in shortIdx) {
            val (start, dur) = list[idx]
            val gap = start - prevEnd
            run = if (gap in 40..260) run + 1 else 1
            if (run == 4) groups++
            prevEnd = start + dur
        }
        if (groups >= 2 && timeMs - lastCoMs > 10_000) { lastCoMs = timeMs; return Kind.CO }
        if (groups >= 2) { lastCoMs = timeMs; return null }

        // Rauch: ≥ 5 Pulse von 0,3–0,8 s, Lücken 0,3–0,8 s bzw. 1,1–2,2 s nach jedem dritten
        val long = list.filter { it.second in 300..800 }
        if (long.size >= 5) {
            var ok = 0
            for (j in 1 until long.size) {
                val gap = long[j].first - (long[j - 1].first + long[j - 1].second)
                if (gap in 250..850 || gap in 1100..2300) ok++
            }
            if (ok >= 4) {
                val isNew = timeMs - lastSmokeMs > 10_000
                lastSmokeMs = timeMs
                return if (isNew) Kind.SMOKE else null
            }
        }
        return null
    }

    /** Ob der Alarm gerade noch zu hören ist (Treffer in den letzten [holdMs]). */
    fun smokeActive(holdMs: Long = 10_000) = timeMs - lastSmokeMs < holdMs
    fun coActive(holdMs: Long = 15_000) = timeMs - lastCoMs < holdMs
}
