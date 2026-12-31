package de.phonerevive.core.sound

/**
 * Geräuschklassen für HA, gebildet aus den 521 AudioSet-Klassen von YAMNet
 * (Indizes laut yamnet_label_list.txt, 0-basiert).
 */
enum class SoundType(val id: String, val label: String, val classes: IntArray, val threshold: Float) {
    SMOKE_ALARM("rauchmelder", "Rauchmelder", intArrayOf(393, 394), 0.3f),
    GLASS("glasbruch", "Glasbruch", intArrayOf(437, 464), 0.35f),
    BABY("baby", "Baby weint", intArrayOf(20), 0.4f),
    DOG("hund", "Hund bellt", intArrayOf(69, 70, 117), 0.45f),
    CAT("katze", "Katze", intArrayOf(78), 0.45f),
    DOORBELL("klingel", "Türklingel", intArrayOf(349, 350), 0.4f),
    KNOCK("klopfen", "Klopfen", intArrayOf(353), 0.45f),
    SCREAM("schrei", "Schrei", intArrayOf(11), 0.5f),
    SIREN("sirene", "Sirene", intArrayOf(390, 391, 317, 318, 319), 0.4f),
    ALARM("alarm", "Wecker/Alarm", intArrayOf(382, 389, 392), 0.45f),
    PHONE("telefon", "Telefon klingelt", intArrayOf(384), 0.45f),
    WATER("wasser", "Wasser läuft", intArrayOf(364, 282), 0.5f),
    SPEECH("sprache", "Sprache", intArrayOf(0), 0.6f),
    ;

    companion object {
        /** Typen, die standardmäßig als Ereignis gemeldet werden (Sprache nur auf Wunsch, Datenschutz). */
        val defaults = values().filter { it != SPEECH && it != WATER }.toSet()
        fun byId(id: String) = values().firstOrNull { it.id == id }
    }
}

/**
 * Macht aus den Klassen-Wahrscheinlichkeiten Ereignisse: ein Typ meldet sich, wenn er über der
 * Schwelle liegt, und danach erst wieder nach [cooldownMs]. [active] hält je Typ fest, ob er
 * gerade zu hören ist (für binäre Sensoren).
 */
class SoundEventFilter(var enabled: Set<SoundType> = SoundType.defaults, private val cooldownMs: Long = 15_000, private val holdMs: Long = 5_000) {
    private val lastFired = HashMap<SoundType, Long>()
    private val lastSeen = HashMap<SoundType, Long>()
    /** Empfindlichkeit: < 1 senkt die Schwellen (empfindlicher), > 1 hebt sie an. */
    var sensitivityFactor = 1f

    data class Hit(val type: SoundType, val score: Float)

    /** [scores]: 521 Werte (0..1). Gibt neue Ereignisse zurück, stärkstes zuerst. */
    fun onScores(scores: FloatArray, now: Long): List<Hit> {
        val hits = ArrayList<Hit>()
        for (t in enabled) {
            var s = 0f
            for (c in t.classes) if (c < scores.size && scores[c] > s) s = scores[c]
            if (s >= t.threshold * sensitivityFactor) {
                lastSeen[t] = now
                val last = lastFired[t]
                if (last == null || now - last >= cooldownMs) { lastFired[t] = now; hits += Hit(t, s) }
            }
        }
        return hits.sortedByDescending { it.score }
    }

    fun active(t: SoundType, now: Long) = lastSeen[t]?.let { now - it < holdMs } ?: false

    /** Name der stärksten Klasse (für die Anzeige „zuletzt gehört“). */
    fun best(scores: FloatArray, labels: List<String>): Pair<String, Float>? {
        var bi = -1; var bs = 0f
        for (i in scores.indices) if (scores[i] > bs) { bs = scores[i]; bi = i }
        return if (bi >= 0 && bi < labels.size) labels[bi] to bs else null
    }
}
