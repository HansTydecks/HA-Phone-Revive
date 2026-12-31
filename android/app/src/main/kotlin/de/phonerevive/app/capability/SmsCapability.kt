package de.phonerevive.app.capability

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SmsMessage
import de.phonerevive.core.entity.ActionArg
import de.phonerevive.core.entity.ArgType
import de.phonerevive.core.entity.Command
import de.phonerevive.core.entity.DeviceAction
import de.phonerevive.core.entity.EntityCategory
import de.phonerevive.core.entity.EntityKind
import de.phonerevive.core.entity.EntitySpec
import de.phonerevive.core.util.Log

/**
 * SMS-Gateway über die SIM-Karte, ganz ohne mobile Daten: HA kann bei Alarm oder Stromausfall
 * per SMS benachrichtigen, eingehende SMS werden zu HA-Ereignissen (z. B. „Heizung an“ von
 * unterwegs). Aus Sicherheitsgründen gelten nur Nummern aus der Freigabeliste.
 */
class SmsCapability(sat: SatelliteContext) : AppCapability(sat) {
    private val store = sat.config.store
    @Volatile private var allowed = parse(store.getString("sms.allowed", ""))
    private var receiver: BroadcastReceiver? = null

    private fun parse(s: String) = s.split(',', ';', ' ').map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
    private fun normalize(n: String) = n.filter { it.isDigit() || it == '+' }.let { if (it.startsWith("00")) "+" + it.drop(2) else it }

    /** Vergleich über die letzten 9 Ziffern (0171… und +49171… sind dieselbe Nummer). */
    private fun isAllowed(n: String): Boolean {
        if (allowed.isEmpty()) return false
        val tail = normalize(n).takeLast(9)
        return allowed.any { it.takeLast(9) == tail }
    }

    override fun start() {
        registry.register(EntitySpec("sms_allowed", "SMS-Nummern (Freigabe)", EntityKind.TEXT, category = EntityCategory.CONFIG, icon = "mdi:phone-check",
            textMaxLength = 255), allowed.joinToString(",")) { c ->
            if (c is Command.SetText) { allowed = parse(c.value); store.putString("sms.allowed", allowed.joinToString(",")); registry.update("sms_allowed", allowed.joinToString(",")) }
        }
        registry.register(EntitySpec("sms_last", "Letzte SMS", EntityKind.TEXT_SENSOR, icon = "mdi:message-text"), "")
        registry.register(EntitySpec("sms_sent", "SMS gesendet", EntityKind.SENSOR, icon = "mdi:message-arrow-right", accuracy = 0,
            category = EntityCategory.DIAGNOSTIC), store.getInt("sms.sent", 0).toFloat())
        registry.registerAction(DeviceAction("sms_senden", listOf(ActionArg("nummer", ArgType.STRING), ActionArg("text", ArgType.STRING))) { a ->
            send((a["nummer"] as? String).orEmpty(), (a["text"] as? String).orEmpty())
        })
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { onSms(i) }
        }
        ctx.registerReceiver(r, IntentFilter("android.provider.Telephony.SMS_RECEIVED").apply { priority = 999 })
        receiver = r
    }

    override fun stop() { receiver?.let { runCatching { ctx.unregisterReceiver(it) } }; receiver = null }

    private fun send(number: String, text: String) {
        if (number.isBlank() || text.isBlank()) return
        if (!isAllowed(number)) { Log.w("SMS", "Nummer nicht freigegeben, SMS nicht gesendet"); return }
        runCatching {
            @Suppress("DEPRECATION")
            val sms = SmsManager.getDefault()
            val parts = sms.divideMessage(text.take(1000))
            if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null) else sms.sendTextMessage(number, null, text, null, null)
            val n = store.getInt("sms.sent", 0) + 1
            store.putInt("sms.sent", n)
            sat.main.post { registry.update("sms_sent", n.toFloat()) }
            Log.i("SMS", "SMS gesendet (${text.length} Zeichen)")
        }.onFailure { Log.w("SMS", "Senden fehlgeschlagen: $it") }
    }

    @Suppress("DEPRECATION")
    private fun onSms(i: Intent) {
        val pdus = (i.extras?.get("pdus") as? Array<*>) ?: return
        val format = i.getStringExtra("format")
        val msgs = pdus.mapNotNull { p ->
            (p as? ByteArray)?.let { if (Build.VERSION.SDK_INT >= 23 && format != null) SmsMessage.createFromPdu(it, format) else SmsMessage.createFromPdu(it) }
        }
        if (msgs.isEmpty()) return
        val from = msgs[0].originatingAddress ?: ""
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        val known = isAllowed(from)
        Log.i("SMS", "SMS empfangen (${if (known) "freigegebene Nummer" else "unbekannte Nummer"})")
        sat.main.post {
            registry.update("sms_last", (if (known) "" else "[unbekannt] ") + body.take(240), force = true)
            sat.haEvent("sms", mapOf("from" to from, "text" to body.take(1000), "allowed" to known.toString()))
        }
    }
}
