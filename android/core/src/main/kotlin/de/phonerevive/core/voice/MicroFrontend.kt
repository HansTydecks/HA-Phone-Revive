package de.phonerevive.core.voice

/**
 * Audio-Vorverarbeitung für microWakeWord: Kotlin-Fassung des TensorFlow-Lite-Micro-Frontends
 * (tensorflow/lite/experimental/microfrontend, Apache-2.0) samt der Festkomma-FFT von KISS FFT
 * (BSD-3-Clause, Mark Borgerding), mit den Einstellungen von pymicro-features / ESPHome:
 * 30-ms-Fenster, 10 ms Schritt, 40 Mel-Kanäle (125–7500 Hz), Rauschreduktion, PCAN, Log-Skala.
 *
 * Die Rechnung ist bewusst ganzzahlig und Schritt für Schritt wie im C-Original, damit die
 * Merkmale bitgenau gleich sind (geprüft gegen pymicro-features im Unit-Test). Nur dann passen
 * sie zu den trainierten Modellen.
 *
 * Nutzung: [process] mit je 160 Samples (10 ms, 16 kHz, 16 Bit) aufrufen; ab dem dritten Aufruf
 * kommt pro Aufruf ein Vektor mit 40 Werten zurück.
 */
class MicroFrontend {
    companion object {
        const val SAMPLE_RATE = 16000
        const val STEP_SAMPLES = 160
        const val NUM_CHANNELS = 40
        /** Umrechnung des 16-Bit-Ausgangs in die Gleitkomma-Merkmale der Modelle. */
        const val FLOAT_SCALE = 0.0390625f

        private const val WINDOW_SIZE = 480
        private const val FFT_SIZE = 512
        private const val WINDOW_BITS = 12
        private const val FILTERBANK_BITS = 12
        private const val NOISE_REDUCTION_BITS = 14
        private const val SMOOTHING_BITS = 10
        private const val PCAN_SNR_BITS = 12
        private const val PCAN_OUTPUT_BITS = 6
        private const val WDF_BITS = 32
        private const val WDF_LUT_SIZE = 4 * WDF_BITS - 3
        private const val LOG_SCALE_LOG2 = 16
        private const val LOG_SEGMENTS_LOG2 = 7
        private const val LOG_SCALE = 65536
        private const val LOG_COEFF = 45426L
        private const val LOG_SCALE_SHIFT = 6

        private val LOG_LUT = intArrayOf(
            0, 224, 442, 654, 861, 1063, 1259, 1450, 1636, 1817, 1992, 2163,
            2329, 2490, 2646, 2797, 2944, 3087, 3224, 3358, 3487, 3611, 3732, 3848,
            3960, 4068, 4172, 4272, 4368, 4460, 4549, 4633, 4714, 4791, 4864, 4934,
            5001, 5063, 5123, 5178, 5231, 5280, 5326, 5368, 5408, 5444, 5477, 5507,
            5533, 5557, 5578, 5595, 5610, 5622, 5631, 5637, 5640, 5641, 5638, 5633,
            5626, 5615, 5602, 5586, 5568, 5547, 5524, 5498, 5470, 5439, 5406, 5370,
            5332, 5291, 5249, 5203, 5156, 5106, 5054, 5000, 4944, 4885, 4825, 4762,
            4697, 4630, 4561, 4490, 4416, 4341, 4264, 4184, 4103, 4020, 3935, 3848,
            3759, 3668, 3575, 3481, 3384, 3286, 3186, 3084, 2981, 2875, 2768, 2659,
            2549, 2437, 2323, 2207, 2090, 1971, 1851, 1729, 1605, 1480, 1353, 1224,
            1094, 963, 830, 695, 559, 421, 282, 142, 0, 0,
        )

        /**
         * Filterbank-Gewichte (Q12) genau wie FilterbankPopulateState sie mit glibc-log1pf berechnet.
         * Eine eigene Berechnung in Kotlin weicht durch Rundung bei zwei Werten um 1 ab; die Modelle
         * sind mit diesen Werten trainiert, deshalb stehen sie hier fest.
         */
        private val WEIGHTS_TXT = (
            "0 1377 0 0 2852 321 0 0 1971 0 0 0 0 3701 1408 0 0 3281 1124 0 0 3124 1087 0 " +
            "0 3201 1272 0 0 3488 1655 0 0 3963 2218 513 2943 1314 0 0 3817 2258 731 0 0 3332 1866 430 " +
            "3117 1734 377 0 0 3141 1833 548 3381 2139 918 0 0 3814 2632 1470 325 0 0 0 0 3294 2185 1092 " +
            "15 0 0 0 0 3049 2003 972 4051 3048 2058 1082 118 0 0 0 0 3263 2324 1398 482 0 0 0 " +
            "0 3674 2782 1899 1028 167 0 0 3411 2570 1738 915 102 0 0 0 0 3393 2598 1810 1032 261 0 0 " +
            "3594 2840 2093 1353 621 0 0 0 0 3993 3275 2564 1861 1163 473 0 0 3885 3207 2536 1870 1211 557 0 " +
            "0 4006 3364 2727 2096 1471 850 235 3721 3117 2517 1922 1331 746 165 0 0 3685 3113 2546 1983 1424 870 320 " +
            "3869 3327 2789 2255 1725 1198 676 157 3737 3226 2717 2213 1711 1214 719 228 3836 3352 2870 2392 1917 1445 976 510 " +
            "46 0 0 0 0 3682 3225 2770 2319 1870 1424 980 539 101 0 0 3762 3329 2898 2471 2045 1622 1202 784 " +
            "368 0 0 0 0 4050 3639 3231 2824 2420 2018 1618 1220 825 432 40 3747 3360 2975 2592 2211 1832 1455 1079 " +
            "706 335 0 0 4061 3693 3328 2964 2601 2241 1882 1526 1170 817 465 115 3863 3516 3171 2827 2486 2145 1807 1469 " +
            "1134 800 467 136 3903 3575 3248 2923 2599 2277 1956 1636 1318 1002 686 372 60 0 0 0 0 3844 3534 3226 " +
            "2918 2612 2307 2004 1702 1401 1101 802 505 209 0 0 4010 3716 3423 3132 2841 2552 2264 1977 1692 1407 1123 841 " +
            "560 279 0 0"
        )
        private val UNWEIGHTS_TXT = (
            "0 2719 0 0 1244 3775 0 0 2125 0 0 0 0 395 2688 0 0 815 2972 0 0 972 3009 0 " +
            "0 895 2824 0 0 608 2441 0 0 133 1878 3583 1153 2782 0 0 279 1838 3365 0 0 764 2230 3666 " +
            "979 2362 3719 0 0 955 2263 3548 715 1957 3178 0 0 282 1464 2626 3771 0 0 0 0 802 1911 3004 " +
            "4081 0 0 0 0 1047 2093 3124 45 1048 2038 3014 3978 0 0 0 0 833 1772 2698 3614 0 0 0 " +
            "0 422 1314 2197 3068 3929 0 0 685 1526 2358 3181 3994 0 0 0 0 703 1498 2286 3064 3835 0 0 " +
            "502 1256 2003 2743 3475 0 0 0 0 103 821 1532 2235 2933 3623 0 0 211 889 1560 2226 2885 3539 0 " +
            "0 90 732 1369 2000 2625 3246 3861 375 979 1579 2174 2765 3350 3931 0 0 411 983 1550 2113 2672 3226 3776 " +
            "227 769 1307 1841 2371 2898 3420 3939 359 870 1379 1883 2385 2882 3377 3868 260 744 1226 1704 2179 2651 3120 3586 " +
            "4050 0 0 0 0 414 871 1326 1777 2226 2672 3116 3557 3995 0 0 334 767 1198 1625 2051 2474 2894 3312 " +
            "3728 0 0 0 0 46 457 865 1272 1676 2078 2478 2876 3271 3664 4056 349 736 1121 1504 1885 2264 2641 3017 " +
            "3390 3761 0 0 35 403 768 1132 1495 1855 2214 2570 2926 3279 3631 3981 233 580 925 1269 1610 1951 2289 2627 " +
            "2962 3296 3629 3960 193 521 848 1173 1497 1819 2140 2460 2778 3094 3410 3724 4036 0 0 0 0 252 562 870 " +
            "1178 1484 1789 2092 2394 2695 2995 3294 3591 3887 0 0 86 380 673 964 1255 1544 1832 2119 2404 2689 2973 3255 " +
            "3536 3817 4096 0"
        )

        /** Anzahl Bits bis einschließlich des höchsten gesetzten (0 für 0). */
        private fun msb32(n: Int): Int = 32 - Integer.numberOfLeadingZeros(n)
        private fun msb64(n: Long): Int = 64 - java.lang.Long.numberOfLeadingZeros(n)
        private fun parseTable(t: String): ShortArray =
            t.trim().split(' ').map { it.toInt().toShort() }.toShortArray()
        private fun u32(v: Long): Long = v and 0xFFFFFFFFL
        private fun freqToMel(freq: Float): Float = 1127.0f * Math.log1p((freq / 700.0f).toDouble()).toFloat()
    }

    // ---------- Fenster ----------
    private val coefficients = ShortArray(WINDOW_SIZE)
    private val input = ShortArray(WINDOW_SIZE)
    private val windowed = ShortArray(WINDOW_SIZE)
    private var inputUsed = 0
    private var maxAbs = 0

    // ---------- FFT (KISS FFT, 16 Bit Festkomma, reelle FFT der Länge 512 über komplexe 256) ----------
    private val ncfft = FFT_SIZE / 2
    private val twR = ShortArray(ncfft)
    private val twI = ShortArray(ncfft)
    private val superR = ShortArray(ncfft / 2)
    private val superI = ShortArray(ncfft / 2)
    private val factors: IntArray
    private val fftIn = ShortArray(FFT_SIZE)
    private val bufR = ShortArray(ncfft)
    private val bufI = ShortArray(ncfft)
    private val outR = ShortArray(ncfft + 1)
    private val outI = ShortArray(ncfft + 1)

    // ---------- Filterbank ----------
    private var startIndex = 0
    private var endIndex = 0
    private val chanFreqStarts = IntArray(NUM_CHANNELS + 1)
    private val chanWeightStarts = IntArray(NUM_CHANNELS + 1)
    private val chanWidths = IntArray(NUM_CHANNELS + 1)
    private val weights: ShortArray
    private val unweights: ShortArray
    private val energy = IntArray(ncfft + 1)
    private val work = LongArray(NUM_CHANNELS + 1)
    private val signal = LongArray(NUM_CHANNELS) // uint32-Werte

    // ---------- Rauschreduktion und PCAN ----------
    private val evenSmoothing: Int
    private val oddSmoothing: Int
    private val minSignalRemaining: Int
    private val estimate = LongArray(NUM_CHANNELS) // uint32
    private val gainLut = ShortArray(WDF_LUT_SIZE)
    private val snrShift: Int
    private val correctionBits: Int

    init {
        // Hann-Fenster wie WindowPopulateState (in float gerechnet)
        val arg = Math.PI.toFloat() * 2.0f / WINDOW_SIZE.toFloat()
        for (i in 0 until WINDOW_SIZE) {
            val v = 0.5f - 0.5f * Math.cos((arg * (i + 0.5f)).toDouble()).toFloat()
            coefficients[i] = Math.floor((v * (1 shl WINDOW_BITS) + 0.5f).toDouble()).toInt().toShort()
        }

        // Twiddle-Faktoren wie kiss_fft_alloc / kiss_fftr_alloc (in double)
        for (i in 0 until ncfft) {
            val phase = -2 * 3.141592653589793238462643383279502884197169399375105820974944 * i / ncfft
            twR[i] = Math.floor(.5 + 32767 * Math.cos(phase)).toInt().toShort()
            twI[i] = Math.floor(.5 + 32767 * Math.sin(phase)).toInt().toShort()
        }
        for (i in 0 until ncfft / 2) {
            val phase = -3.14159265358979323846264338327 * ((i + 1).toDouble() / ncfft + .5)
            superR[i] = Math.floor(.5 + 32767 * Math.cos(phase)).toInt().toShort()
            superI[i] = Math.floor(.5 + 32767 * Math.sin(phase)).toInt().toShort()
        }
        factors = kfFactor(ncfft)

        // Filterbank wie FilterbankPopulateState
        val numPlus1 = NUM_CHANNELS + 1
        val lower = 125.0f
        val upper = 7500.0f
        val melLow = freqToMel(lower)
        val melHi = freqToMel(upper)
        val melSpacing = (melHi - melLow) / numPlus1.toFloat()
        val centers = FloatArray(numPlus1) { melLow + melSpacing * (it + 1) }
        val spectrumSize = FFT_SIZE / 2 + 1
        val hzPerSbin = 0.5f * SAMPLE_RATE / (spectrumSize.toFloat() - 1)
        startIndex = (1.5f + lower / hzPerSbin).toInt()
        val indexAlignment = 2 // kFilterbankIndexAlignment (4) / sizeof(int16_t)
        val block = 4
        val actualStarts = IntArray(numPlus1)
        val actualWidths = IntArray(numPlus1)
        var chanFreqIndexStart = startIndex
        var weightIndexStart = 0
        var needsZeros = false
        for (chan in 0 until numPlus1) {
            var freqIndex = chanFreqIndexStart
            while (freqToMel(freqIndex * hzPerSbin) <= centers[chan]) freqIndex++
            val width = freqIndex - chanFreqIndexStart
            actualStarts[chan] = chanFreqIndexStart
            actualWidths[chan] = width
            if (width == 0) {
                chanFreqStarts[chan] = 0
                chanWeightStarts[chan] = 0
                chanWidths[chan] = block
                if (!needsZeros) {
                    needsZeros = true
                    for (j in 0 until chan) chanWeightStarts[j] += block
                    weightIndexStart += block
                }
            } else {
                val alignedStart = (chanFreqIndexStart / indexAlignment) * indexAlignment
                val alignedWidth = chanFreqIndexStart - alignedStart + width
                val paddedWidth = (((alignedWidth - 1) / block) + 1) * block
                chanFreqStarts[chan] = alignedStart
                chanWeightStarts[chan] = weightIndexStart
                chanWidths[chan] = paddedWidth
                weightIndexStart += paddedWidth
            }
            chanFreqIndexStart = freqIndex
        }
        weights = parseTable(WEIGHTS_TXT)
        unweights = parseTable(UNWEIGHTS_TXT)
        check(weights.size == weightIndexStart) { "Filterbank-Tabelle passt nicht" }
        for (chan in 0 until numPlus1) {
            val frequency = actualStarts[chan] + actualWidths[chan]
            if (frequency > endIndex) endIndex = frequency
        }

        // Rauschreduktion (float → uint16 wird abgeschnitten)
        evenSmoothing = (0.025f * (1 shl NOISE_REDUCTION_BITS)).toInt()
        oddSmoothing = (0.06f * (1 shl NOISE_REDUCTION_BITS)).toInt()
        minSignalRemaining = (0.05f * (1 shl NOISE_REDUCTION_BITS)).toInt()

        // PCAN-Verstärkungstabelle wie PcanGainControlPopulateState
        val inputCorrectionBits = msb32(FFT_SIZE) - 1 - (FILTERBANK_BITS / 2)
        correctionBits = inputCorrectionBits
        snrShift = 21 - inputCorrectionBits - PCAN_SNR_BITS
        val inputBits = SMOOTHING_BITS - inputCorrectionBits
        gainLut[0] = pcanGain(inputBits, 0)
        gainLut[1] = pcanGain(inputBits, 1)
        for (interval in 2..WDF_BITS) {
            val x0 = 1L shl (interval - 1)
            val x1 = x0 + (x0 shr 1)
            val x2 = if (interval == WDF_BITS) x0 + (x0 - 1) else 2 * x0
            val y0 = pcanGain(inputBits, x0).toInt()
            val y1 = pcanGain(inputBits, x1).toInt()
            val y2 = pcanGain(inputBits, x2).toInt()
            val diff1 = y1 - y0
            val diff2 = y2 - y0
            val a1 = 4 * diff1 - diff2
            val a2 = diff2 - a1
            val base = 4 * interval - 6
            gainLut[base] = y0.toShort()
            gainLut[base + 1] = a1.toShort()
            gainLut[base + 2] = a2.toShort()
        }
        reset()
    }

    private fun pcanGain(inputBits: Int, x: Long): Short {
        val xf = x.toFloat() / (1L shl inputBits).toFloat()
        val g = (1L shl 21).toFloat() * Math.pow((xf + 80.0f).toDouble(), (-0.95f).toDouble()).toFloat()
        if (g > 0x7FFF) return 0x7FFF
        return (g + 0.5f).toInt().toShort()
    }

    fun reset() {
        input.fill(0); windowed.fill(0)
        inputUsed = 0; maxAbs = 0
        fftIn.fill(0); outR.fill(0); outI.fill(0)
        work.fill(0)
        estimate.fill(0)
    }

    /**
     * Verarbeitet bis zu 160 Samples ab [offset]. Gibt 40 Merkmale zurück, sobald ein volles
     * Fenster vorliegt, sonst null. [consumed] meldet, wie viele Samples gelesen wurden.
     */
    fun process(samples: ShortArray, offset: Int = 0, count: Int = STEP_SAMPLES, consumed: IntArray? = null): FloatArray? {
        val raw = processRaw(samples, offset, count, consumed) ?: return null
        return FloatArray(NUM_CHANNELS) { raw[it] * FLOAT_SCALE }
    }

    /** Wie [process], aber die 16-Bit-Rohwerte des Frontends. */
    fun processRaw(samples: ShortArray, offset: Int = 0, count: Int = STEP_SAMPLES, consumed: IntArray? = null): IntArray? {
        // Fenster füllen
        val n = minOf(WINDOW_SIZE - inputUsed, count)
        System.arraycopy(samples, offset, input, inputUsed, n)
        consumed?.set(0, n)
        inputUsed += n
        if (inputUsed < WINDOW_SIZE) return null
        var maxAbsOut = 0
        for (i in 0 until WINDOW_SIZE) {
            val v = ((input[i].toInt() * coefficients[i].toInt()) shr WINDOW_BITS).toShort()
            windowed[i] = v
            var a = v.toInt()
            if (a < 0) a = (-a).toShort().toInt()
            if (a > maxAbsOut) maxAbsOut = a
        }
        System.arraycopy(input, STEP_SAMPLES, input, 0, WINDOW_SIZE - STEP_SAMPLES)
        inputUsed -= STEP_SAMPLES
        maxAbs = maxAbsOut

        // FFT
        val inputShift = 15 - msb32(maxAbs and 0xFFFF)
        for (i in 0 until WINDOW_SIZE) fftIn[i] = ((windowed[i].toInt() and 0xFFFF) shl inputShift).toShort()
        for (i in WINDOW_SIZE until FFT_SIZE) fftIn[i] = 0
        kissFftr()

        // Energie und Filterbank
        for (i in startIndex until endIndex) {
            val re = outR[i].toInt(); val im = outI[i].toInt()
            energy[i] = re * re + im * im
        }
        accumulateChannels()
        for (i in 0 until NUM_CHANNELS) signal[i] = u32(sqrt64(work[i + 1]) ushr inputShift)

        noiseReduction()
        pcan()
        return logScale()
    }

    // ---------- KISS FFT ----------

    private fun kfFactor(nIn: Int): IntArray {
        val out = ArrayList<Int>()
        var n = nIn
        var p = 4
        val floorSqrt = Math.floor(Math.sqrt(n.toDouble()))
        do {
            while (n % p != 0) {
                p = when (p) { 4 -> 2; 2 -> 3; else -> p + 2 }
                if (p > floorSqrt) p = n
            }
            n /= p
            out += p; out += n
        } while (n > 1)
        return out.toIntArray()
    }

    private fun sround(x: Int): Short = ((x + (1 shl 14)) shr 15).toShort()
    private fun fixdiv(v: Short, div: Int): Short = sround(v * (32767 / div))

    private fun kissFftr() {
        // Komplexe FFT über die gepackten geraden/ungeraden Samples
        kfWork(0, 0, 1, 0)
        var tdcR = bufR[0]; var tdcI = bufI[0]
        tdcR = fixdiv(tdcR, 2); tdcI = fixdiv(tdcI, 2)
        outR[0] = (tdcR + tdcI).toShort()
        outR[ncfft] = (tdcR - tdcI).toShort()
        outI[0] = 0; outI[ncfft] = 0
        for (k in 1..ncfft / 2) {
            var fpkR = bufR[k]; var fpkI = bufI[k]
            var fpnkR = bufR[ncfft - k]; var fpnkI = (-bufI[ncfft - k]).toShort()
            fpkR = fixdiv(fpkR, 2); fpkI = fixdiv(fpkI, 2)
            fpnkR = fixdiv(fpnkR, 2); fpnkI = fixdiv(fpnkI, 2)
            val f1kR = (fpkR + fpnkR).toShort(); val f1kI = (fpkI + fpnkI).toShort()
            val f2kR = (fpkR - fpnkR).toShort(); val f2kI = (fpkI - fpnkI).toShort()
            val sR = superR[k - 1].toInt(); val sI = superI[k - 1].toInt()
            val twR2 = sround(f2kR * sR - f2kI * sI); val twI2 = sround(f2kR * sI + f2kI * sR)
            outR[k] = ((f1kR + twR2) shr 1).toShort()
            outI[k] = ((f1kI + twI2) shr 1).toShort()
            outR[ncfft - k] = ((f1kR - twR2) shr 1).toShort()
            outI[ncfft - k] = ((twI2 - f1kI) shr 1).toShort()
        }
    }

    /**
     * kf_work: [out] Index in bufR/bufI, [f] Index des komplexen Eingangs (Paar fftIn[2f], fftIn[2f+1]),
     * [fstride] Schrittweite, [fi] Position in [factors].
     */
    private fun kfWork(out: Int, f: Int, fstride: Int, fi: Int) {
        val p = factors[fi]
        val m = factors[fi + 1]
        val end = out + p * m
        var o = out
        var src = f
        if (m == 1) {
            do {
                bufR[o] = fftIn[2 * src]; bufI[o] = fftIn[2 * src + 1]
                src += fstride
                o++
            } while (o != end)
        } else {
            do {
                kfWork(o, src, fstride * p, fi + 2)
                src += fstride
                o += m
            } while (o != end)
        }
        when (p) {
            4 -> bfly4(out, fstride, m)
            2 -> bfly2(out, fstride, m)
            else -> throw IllegalStateException("FFT-Faktor $p nicht unterstützt")
        }
    }

    private fun bfly2(out: Int, fstride: Int, mIn: Int) {
        var a = out; var b = out + mIn; var tw = 0; var m = mIn
        do {
            bufR[a] = fixdiv(bufR[a], 2); bufI[a] = fixdiv(bufI[a], 2)
            bufR[b] = fixdiv(bufR[b], 2); bufI[b] = fixdiv(bufI[b], 2)
            val tR = sround(bufR[b] * twR[tw] - bufI[b] * twI[tw])
            val tI = sround(bufR[b] * twI[tw] + bufI[b] * twR[tw])
            tw += fstride
            bufR[b] = (bufR[a] - tR).toShort(); bufI[b] = (bufI[a] - tI).toShort()
            bufR[a] = (bufR[a] + tR).toShort(); bufI[a] = (bufI[a] + tI).toShort()
            a++; b++
        } while (--m > 0)
    }

    private fun bfly4(out: Int, fstride: Int, m: Int) {
        var tw1 = 0; var tw2 = 0; var tw3 = 0
        var k = m
        var f = out
        val m2 = 2 * m; val m3 = 3 * m
        do {
            for (idx in intArrayOf(f, f + m, f + m2, f + m3)) {
                bufR[idx] = fixdiv(bufR[idx], 4); bufI[idx] = fixdiv(bufI[idx], 4)
            }
            val s0R = sround(bufR[f + m] * twR[tw1] - bufI[f + m] * twI[tw1])
            val s0I = sround(bufR[f + m] * twI[tw1] + bufI[f + m] * twR[tw1])
            val s1R = sround(bufR[f + m2] * twR[tw2] - bufI[f + m2] * twI[tw2])
            val s1I = sround(bufR[f + m2] * twI[tw2] + bufI[f + m2] * twR[tw2])
            val s2R = sround(bufR[f + m3] * twR[tw3] - bufI[f + m3] * twI[tw3])
            val s2I = sround(bufR[f + m3] * twI[tw3] + bufI[f + m3] * twR[tw3])
            val s5R = (bufR[f] - s1R).toShort(); val s5I = (bufI[f] - s1I).toShort()
            bufR[f] = (bufR[f] + s1R).toShort(); bufI[f] = (bufI[f] + s1I).toShort()
            val s3R = (s0R + s2R).toShort(); val s3I = (s0I + s2I).toShort()
            val s4R = (s0R - s2R).toShort(); val s4I = (s0I - s2I).toShort()
            bufR[f + m2] = (bufR[f] - s3R).toShort(); bufI[f + m2] = (bufI[f] - s3I).toShort()
            tw1 += fstride; tw2 += fstride * 2; tw3 += fstride * 3
            bufR[f] = (bufR[f] + s3R).toShort(); bufI[f] = (bufI[f] + s3I).toShort()
            bufR[f + m] = (s5R + s4I).toShort(); bufI[f + m] = (s5I - s4R).toShort()
            bufR[f + m3] = (s5R - s4I).toShort(); bufI[f + m3] = (s5I + s4R).toShort()
            f++
        } while (--k > 0)
    }

    // ---------- Filterbank ----------

    private fun accumulateChannels() {
        var weightAcc = 0L
        var unweightAcc = 0L
        for (i in 0..NUM_CHANNELS) {
            val mag0 = chanFreqStarts[i]
            val ws = chanWeightStarts[i]
            val width = chanWidths[i]
            for (j in 0 until width) {
                // int32 → uint64 mit Vorzeichenerweiterung, wie in C
                val mag = energy.getOrElse(mag0 + j) { 0 }.toLong()
                weightAcc += weights[ws + j].toLong() * mag
                unweightAcc += unweights[ws + j].toLong() * mag
            }
            work[i] = weightAcc
            weightAcc = unweightAcc
            unweightAcc = 0
        }
    }

    private fun sqrt32(numIn: Long): Long {
        var num = numIn
        if (num == 0L) return 0
        var res = 0L
        var maxBit = 32 - msb32(num.toInt())
        maxBit = maxBit or 1
        var bit = 1L shl (31 - maxBit)
        var it = (31 - maxBit) / 2 + 1
        while (it-- > 0) {
            if (num >= res + bit) { num -= res + bit; res = (res ushr 1) + bit } else res = res ushr 1
            bit = bit ushr 2
        }
        if (num > res && res != 0xFFFFL) res++
        return res
    }

    /** Sqrt64 aus filterbank.cc; [num] als uint64. Ergebnis als uint32. */
    private fun sqrt64(numIn: Long): Long {
        if ((numIn ushr 32) == 0L) return sqrt32(numIn)
        var num = numIn.toULong()
        var res = 0UL
        var maxBit = 64 - msb64(numIn)
        maxBit = maxBit or 1
        var bit = 1UL shl (63 - maxBit)
        var it = (63 - maxBit) / 2 + 1
        while (it-- > 0) {
            if (num >= res + bit) { num -= res + bit; res = (res shr 1) + bit } else res = res shr 1
            bit = bit shr 2
        }
        if (num > res && res != 0xFFFFFFFFUL) res++
        return u32(res.toLong())
    }

    // ---------- Rauschreduktion, PCAN, Log ----------

    private fun noiseReduction() {
        for (i in 0 until NUM_CHANNELS) {
            val smoothing = if ((i and 1) == 0) evenSmoothing.toLong() else oddSmoothing.toLong()
            val oneMinus = (1L shl NOISE_REDUCTION_BITS) - smoothing
            val scaledUp = u32(signal[i] shl SMOOTHING_BITS)
            var est = u32(((scaledUp * smoothing).toULong() + (estimate[i] * oneMinus).toULong()).toLong() ushr NOISE_REDUCTION_BITS)
            estimate[i] = est
            if (est > scaledUp) est = scaledUp
            val floor = u32((signal[i] * minSignalRemaining) ushr NOISE_REDUCTION_BITS)
            val subtracted = u32(scaledUp - est) ushr SMOOTHING_BITS
            signal[i] = if (subtracted > floor) subtracted else floor
        }
    }

    private fun wideDynamic(x: Long): Int {
        if (x <= 2) return gainLut[x.toInt()].toInt()
        val interval = msb32(x.toInt())
        val base = 4 * interval - 6
        val frac = ((if (interval < 11) u32(x shl (11 - interval)) else (x ushr (interval - 11))) and 0x3FF).toInt()
        var result = (gainLut[base + 2] * frac) shr 5
        result += (gainLut[base + 1].toInt() shl 5)
        result *= frac
        result = (result + (1 shl 14)) shr 15
        result += gainLut[base].toInt()
        return result.toShort().toInt()
    }

    private fun pcan() {
        for (i in 0 until NUM_CHANNELS) {
            val gain = u32(wideDynamic(estimate[i]).toLong())
            val snr = u32(((signal[i].toULong() * gain.toULong()) shr snrShift).toLong())
            signal[i] = if (snr < (2L shl PCAN_SNR_BITS)) u32((snr * snr) ushr (2 + 2 * PCAN_SNR_BITS - PCAN_OUTPUT_BITS))
            else u32((snr ushr (PCAN_SNR_BITS - PCAN_OUTPUT_BITS)) - (1L shl PCAN_OUTPUT_BITS))
        }
    }

    private fun log2FractionPart(x: Long, log2x: Int): Long {
        var frac = (x - (1L shl log2x)).toInt()
        frac = if (log2x < LOG_SCALE_LOG2) frac shl (LOG_SCALE_LOG2 - log2x) else frac shr (log2x - LOG_SCALE_LOG2)
        val baseSeg = (frac.toLong() and 0xFFFFFFFFL) ushr (LOG_SCALE_LOG2 - LOG_SEGMENTS_LOG2)
        val segUnit = (1 shl LOG_SCALE_LOG2) shr LOG_SEGMENTS_LOG2
        val c0 = LOG_LUT[baseSeg.toInt()]
        val c1 = LOG_LUT[baseSeg.toInt() + 1]
        val segBase = segUnit * baseSeg.toInt()
        val relPos = ((c1 - c0) * (frac - segBase)) shr LOG_SCALE_LOG2
        return u32(frac.toLong() + c0 + relPos)
    }

    private fun log(x: Long): Long {
        val integer = msb32(x.toInt()) - 1
        val fraction = log2FractionPart(x, integer)
        val log2 = u32((integer.toLong() shl LOG_SCALE_LOG2) + fraction)
        val round = (LOG_SCALE / 2).toLong()
        val loge = u32(((LOG_COEFF * log2).toULong() + round.toULong()).toLong() ushr LOG_SCALE_LOG2)
        return u32((u32(loge shl LOG_SCALE_SHIFT) + round) ushr LOG_SCALE_LOG2)
    }

    private fun logScale(): IntArray {
        val out = IntArray(NUM_CHANNELS)
        for (i in 0 until NUM_CHANNELS) {
            var v = signal[i]
            v = if (correctionBits < 0) v ushr -correctionBits else u32(v shl correctionBits)
            v = if (v > 1) log(v) else 0
            out[i] = if (v < 0xFFFF) v.toInt() else 0xFFFF
        }
        return out
    }
}
