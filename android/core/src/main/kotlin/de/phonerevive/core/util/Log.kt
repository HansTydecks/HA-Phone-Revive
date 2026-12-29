package de.phonerevive.core.util

import java.util.concurrent.CopyOnWriteArrayList

/** Plattformunabhängiges Logging. Android hängt android.util.Log an, Tests die Konsole. */
object Log {
    const val ERROR = 1
    const val WARN = 2
    const val INFO = 3
    const val DEBUG = 5

    fun interface Sink { fun log(level: Int, tag: String, msg: String) }

    private val sinks = CopyOnWriteArrayList<Sink>()
    @Volatile var minLevel = INFO

    fun addSink(s: Sink) = sinks.add(s)
    fun removeSink(s: Sink) = sinks.remove(s)

    fun e(tag: String, msg: String) = emit(ERROR, tag, msg)
    fun w(tag: String, msg: String) = emit(WARN, tag, msg)
    fun i(tag: String, msg: String) = emit(INFO, tag, msg)
    fun d(tag: String, msg: String) = emit(DEBUG, tag, msg)

    private fun emit(level: Int, tag: String, msg: String) {
        if (level > minLevel && sinks.isEmpty()) return
        sinks.forEach { runCatching { it.log(level, tag, msg) } }
    }

    val console = Sink { level, tag, msg -> if (level <= minLevel) println("[${"?EWI?D".getOrElse(level) { '?' }}] $tag: $msg") }
}
