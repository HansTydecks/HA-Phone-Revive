package de.phonerevive.app.capability

import android.content.Context
import android.hardware.ConsumerIrManager
import de.phonerevive.core.entity.ActionArg
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.DeviceAction
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.util.Log

/**
 * IR-Sender alter Samsung-, LG-, HTC- und Xiaomi-Geräte als Fernbedienung.
 * Format: "38000:9000,4500,560,560,..." (Trägerfrequenz in Hz, dann Puls/Pause in µs)
 * oder ein Pronto-Hex-Code ("0000 006D ...").
 */
class IrCapability(sat: SatelliteContext) : AppCapability(sat) {
    private val ir = ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    override fun start() {
        if (ir?.hasIrEmitter() != true) return
        registry.register(EntitySpec("ir_send", "IR senden", EntityKind.TEXT, icon = "mdi:remote", textMaxLength = 255), "") { c ->
            if (c is Command.SetText && c.value.isNotBlank()) { send(c.value); registry.update("ir_send", c.value) }
        }
        registry.registerAction(DeviceAction("ir_senden", listOf(ActionArg("frequenz", ArgType.INT), ActionArg("muster", ArgType.STRING))) { args ->
            val f = (args["frequenz"] as? Int) ?: 38000
            transmit(f, parsePattern(args["muster"] as? String ?: ""))
        })
    }

    fun send(code: String) {
        val t = code.trim()
        if (t.startsWith("0000 ")) { pronto(t)?.let { (f, p) -> transmit(f, p) }; return }
        val parts = t.split(':', limit = 2)
        if (parts.size == 2) transmit(parts[0].trim().toIntOrNull() ?: 38000, parsePattern(parts[1]))
        else transmit(38000, parsePattern(t))
    }

    private fun parsePattern(s: String) = s.split(',', ' ', ';').mapNotNull { it.trim().toIntOrNull()?.let { v -> Math.abs(v) } }.filter { it > 0 }.toIntArray()

    private fun transmit(freq: Int, pattern: IntArray) {
        if (pattern.isEmpty()) return
        try { ir?.transmit(freq, pattern) } catch (e: Exception) { Log.w("IR", "Senden fehlgeschlagen: $e") }
    }

    companion object {
        /** Pronto-Hex (rohes Format 0000) in Frequenz und µs-Muster umrechnen. */
        fun pronto(code: String): Pair<Int, IntArray>? {
            val w = code.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull(16) }
            if (w.size < 4 || w[0] != 0) return null
            val freq = (1_000_000 / (w[1] * 0.241246)).toInt()
            val periodUs = 1_000_000.0 / freq
            val pairs = (w[2] + w[3]) * 2
            val pattern = w.drop(4).take(pairs).map { (it * periodUs).toInt() }.toIntArray()
            return freq to pattern
        }
    }
}
