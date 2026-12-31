package de.phonerevive.core.ha

import de.phonerevive.core.util.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Bindet das Gerät im Wizard selbst in Home Assistant ein, nur mit Benutzername und Passwort:
 * meldet sich wie die HA-Apps an (Login-Flow), legt die ESPHome-Integration mit Schlüssel an,
 * erlaubt Aktionen und liest Entities für die Auswahllisten (Steckdose, PV-Sensor).
 * Die Anmeldung gilt nur für die Einrichtung und wird danach widerrufen; gespeichert wird nichts.
 */
class HaSetupClient(baseUrl: String, private val clientId: String = "http://127.0.0.1/phone-revive") {
    val base = baseUrl.trim().trimEnd('/')
    private var accessToken = ""
    private var refreshToken = ""
    val loggedIn: Boolean get() = accessToken.isNotEmpty()

    class HaException(message: String) : IOException(message)

    data class HaEntity(val entityId: String, val name: String, val unit: String, val deviceClass: String, val state: String) {
        val domain: String get() = entityId.substringBefore('.')
    }

    data class SetupResult(val ok: Boolean, val message: String, val entryId: String = "")

    // ---------- HTTP ----------

    private fun call(method: String, path: String, json: Any? = null, form: Map<String, String>? = null, auth: Boolean = true, timeoutMs: Int = 15_000): Pair<Int, String> {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs * 2
        c.instanceFollowRedirects = false
        if (auth && accessToken.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $accessToken")
        val body = when {
            json != null -> { c.setRequestProperty("Content-Type", "application/json"); Json.write(json) }
            form != null -> {
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                form.entries.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
            }
            else -> null
        }
        try {
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return code to text
        } finally {
            c.disconnect()
        }
    }

    private fun obj(text: String): Map<String, Any?> = runCatching { Json.parseObject(text) }.getOrElse { throw HaException("Unerwartete Antwort von Home Assistant") }

    // ---------- Erreichbarkeit und Anmeldung ----------

    /** HA ist erreichbar, aber noch nicht eingerichtet (kein Benutzer angelegt). */
    var needsOnboarding = false
        private set

    /** true, wenn unter der Adresse ein Home Assistant antwortet (ohne Anmeldung). */
    fun probe(timeoutMs: Int = 3000): Boolean = runCatching {
        val (code, text) = call("GET", "/auth/providers", auth = false, timeoutMs = timeoutMs)
        needsOnboarding = code == 400 && text.contains("nboarding")
        (code == 200 && text.contains("homeassistant")) || needsOnboarding
    }.getOrDefault(false)

    /** Anmeldung mit HA-Benutzer. Wirft [HaException] mit verständlicher Meldung. */
    fun login(username: String, password: String) {
        val (c1, t1) = call("POST", "/auth/login_flow", mapOf("client_id" to clientId, "handler" to listOf("homeassistant", null), "redirect_uri" to clientId), auth = false)
        if (c1 != 200) throw HaException("Anmeldung nicht möglich (HTTP $c1)")
        val flowId = obj(t1)["flow_id"] as? String ?: throw HaException("Anmeldung nicht möglich")
        val (c2, t2) = call("POST", "/auth/login_flow/$flowId", mapOf("username" to username, "password" to password, "client_id" to clientId), auth = false)
        val r = obj(t2)
        if (c2 != 200) throw HaException("Anmeldung fehlgeschlagen (HTTP $c2)")
        when (r["type"]) {
            "create_entry" -> {}
            "form" -> {
                if (r["step_id"] == "mfa") throw HaException("Zwei-Faktor-Anmeldung wird hier nicht unterstützt. Bitte einen eigenen HA-Benutzer ohne 2FA nutzen.")
                throw HaException("Benutzername oder Passwort falsch")
            }
            else -> throw HaException("Anmeldung abgebrochen: ${r["reason"] ?: r["type"]}")
        }
        val code = r["result"] as? String ?: throw HaException("Anmeldung ohne Ergebnis")
        val (c3, t3) = call("POST", "/auth/token", form = mapOf("grant_type" to "authorization_code", "code" to code, "client_id" to clientId), auth = false)
        if (c3 != 200) throw HaException("Token nicht erhalten (HTTP $c3)")
        val tok = obj(t3)
        accessToken = tok["access_token"] as? String ?: throw HaException("Token nicht erhalten")
        refreshToken = tok["refresh_token"] as? String ?: ""
    }

    /** Anmeldung widerrufen (löscht den Refresh-Token in HA). */
    fun logout() {
        if (refreshToken.isNotEmpty()) runCatching {
            val (code, _) = call("POST", "/auth/revoke", form = mapOf("token" to refreshToken), auth = false)
            if (code == 404) call("POST", "/auth/token", form = mapOf("action" to "revoke", "token" to refreshToken), auth = false)
        }
        accessToken = ""; refreshToken = ""
    }

    // ---------- Einrichtung ----------

    private fun flowStep(path: String, data: Map<String, Any?>): Map<String, Any?> {
        val (code, text) = call("POST", path, data)
        if (code == 401) throw HaException("Nicht angemeldet")
        if (code == 403) throw HaException("Der HA-Benutzer braucht Administrator-Rechte")
        if (code !in 200..299) throw HaException("Home Assistant meldet HTTP $code")
        return obj(text)
    }

    /**
     * Fügt das Gerät über den ESPHome-Config-Flow hinzu (Host, Port, Schlüssel) und erlaubt
     * Aktionen. Ist es schon eingerichtet, werden nur die Optionen gesetzt.
     */
    fun addEspHome(host: String, port: Int, noisePsk: String, deviceName: String, allowActions: Boolean = true): SetupResult {
        val statesBefore = stateCount()
        var r = flowStep("/api/config/config_entries/flow", mapOf("handler" to "esphome", "show_advanced_options" to false))
        var entryId = ""
        var sentHost = false
        var sentKey = false
        for (round in 0 until 6) {
            val type = r["type"] as? String
            val step = r["step_id"] as? String
            val flowId = r["flow_id"] as? String ?: ""
            @Suppress("UNCHECKED_CAST")
            val errors = (r["errors"] as? Map<String, Any?>).orEmpty()
            when {
                type == "create_entry" -> {
                    @Suppress("UNCHECKED_CAST")
                    entryId = ((r["result"] as? Map<String, Any?>)?.get("entry_id") as? String).orEmpty()
                    break
                }
                type == "abort" && (r["reason"] as? String).orEmpty().startsWith("already_configured") -> { entryId = findEntry(deviceName, host); break }
                type == "abort" -> return SetupResult(false, "Einrichtung abgebrochen: ${r["reason"]}")
                type == "form" && step == "user" -> {
                    if (sentHost) return SetupResult(false, "HA erreicht das Gerät nicht unter $host:$port (${errors.values.joinToString()}). Gleiches Netz?")
                    sentHost = true
                    r = flowStep("/api/config/config_entries/flow/$flowId", mapOf("host" to host, "port" to port))
                }
                type == "form" && (step == "encryption_key" || step == "reauth_confirm") -> {
                    if (sentKey) return SetupResult(false, "HA lehnt den Schlüssel ab")
                    sentKey = true
                    r = flowStep("/api/config/config_entries/flow/$flowId", mapOf("noise_psk" to noisePsk))
                }
                type == "form" && step == "discovery_confirm" -> r = flowStep("/api/config/config_entries/flow/$flowId", emptyMap())
                type == "form" && step == "name_conflict" -> r = flowStep("/api/config/config_entries/flow/$flowId", mapOf("next_step_id" to "name_conflict_overwrite"))
                type == "menu" -> {
                    @Suppress("UNCHECKED_CAST")
                    val opts = (r["menu_options"] as? List<Any?>).orEmpty().map { it.toString() }
                    val pick = opts.firstOrNull { it.contains("overwrite") || it.contains("migrate") } ?: opts.firstOrNull() ?: break
                    r = flowStep("/api/config/config_entries/flow/$flowId", mapOf("next_step_id" to pick))
                }
                else -> return SetupResult(false, "Unerwarteter Schritt in HA: ${step ?: type}")
            }
        }
        if (entryId.isEmpty()) return SetupResult(false, "Gerät hinzugefügt, Eintrag aber nicht gefunden")
        // Optionen erst ändern, wenn HA den Eintrag fertig geladen hat (sonst stört das Neuladen die Einrichtung)
        for (i in 0 until 40) { if (entryState(entryId) == "loaded") break; Thread.sleep(250) }
        // … und die Entities des Geräts angelegt sind (sie kommen erst nach dem Verbindungsaufbau)
        var last = -1
        var stableSince = System.currentTimeMillis()
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            val n = stateCount()
            if (n != last) { last = n; stableSince = System.currentTimeMillis() }
            else if (n > statesBefore && System.currentTimeMillis() - stableSince > 2000) break
            Thread.sleep(300)
        }
        if (allowActions && !setAllowActions(entryId)) return SetupResult(true, "Hinzugefügt. „Aktionen ausführen erlauben“ bitte in HA selbst einschalten.", entryId)
        return SetupResult(true, "Gerät in Home Assistant eingerichtet", entryId)
    }

    private fun findEntry(name: String, host: String): String {
        val (code, text) = call("GET", "/api/config/config_entries/entry?domain=esphome")
        if (code != 200) return ""
        val list = runCatching { Json.parse(text) as? List<*> }.getOrNull().orEmpty().filterIsInstance<Map<*, *>>()
        return (list.firstOrNull { it["title"] == name } ?: list.firstOrNull { (it["title"] as? String)?.contains(host) == true } ?: list.singleOrNull())
            ?.get("entry_id") as? String ?: ""
    }

    private fun stateCount(): Int = runCatching {
        val (code, text) = call("GET", "/api/states")
        if (code == 200) (Json.parse(text) as? List<*>)?.size ?: 0 else 0
    }.getOrDefault(0)

    private fun entryState(entryId: String): String = runCatching {
        val (code, text) = call("GET", "/api/config/config_entries/entry?domain=esphome")
        if (code != 200) return ""
        (Json.parse(text) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().firstOrNull { it["entry_id"] == entryId }?.get("state") as? String ?: ""
    }.getOrDefault("")

    /** Option „Aktionen ausführen erlauben“ der ESPHome-Integration setzen. */
    fun setAllowActions(entryId: String): Boolean = runCatching {
        val r = flowStep("/api/config/config_entries/options/flow", mapOf("handler" to entryId, "show_advanced_options" to false))
        val flowId = r["flow_id"] as? String ?: return false
        flowStep("/api/config/config_entries/options/flow/$flowId", mapOf("allow_service_calls" to true))["type"] == "create_entry"
    }.getOrDefault(false)

    /** Alle Entities mit Namen, Einheit und Geräteklasse. */
    fun entities(): List<HaEntity> {
        val (code, text) = call("GET", "/api/states")
        if (code != 200) throw HaException("Entities nicht lesbar (HTTP $code)")
        return (Json.parse(text) as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { s ->
            val id = s["entity_id"] as? String ?: return@mapNotNull null
            val a = s["attributes"] as? Map<*, *> ?: emptyMap<String, Any?>()
            HaEntity(id, a["friendly_name"] as? String ?: id, a["unit_of_measurement"] as? String ?: "", a["device_class"] as? String ?: "", s["state"] as? String ?: "")
        }
    }

    /** HA-Konfiguration: Ortsname, Zeitzone, Version. */
    fun config(): Map<String, Any?> {
        val (code, text) = call("GET", "/api/config")
        return if (code == 200) obj(text) else emptyMap()
    }

    companion object {
        /** Steckdosen-Kandidaten, passende zuerst (Raum/Name im Entity-Namen). */
        /** Entities, die zu diesem Gerät selbst gehören (Name beginnt mit dem Gerätenamen). */
        private fun isOwn(e: HaEntity, ownName: String): Boolean {
            if (ownName.isBlank()) return false
            if (e.name.startsWith(ownName, true)) return true
            // Direkt nach dem Einrichten fehlt der Gerätename oft noch im Anzeigenamen; die Entity-ID hat ihn
            return e.entityId.substringAfter('.').startsWith(slugify(ownName) + "_")
        }

        /** Wie HA (unidecode + slugify): „Küche Assistent“ → „kuche_assistent“. */
        fun slugify(s: String): String {
            val n = java.text.Normalizer.normalize(s.lowercase().replace("ß", "ss"), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            return n.replace(Regex("[^a-z0-9]+"), "_").trim('_')
        }

        private val plugWords = listOf("steckdose", "plug", "outlet", "socket", "zwischenstecker", "laden", "ladegerät", "netzteil")

        /** Schaltbare Steckdosen, die zum Gerät passen (Raum, Name, „Tablet“ …) zuerst; eigene Schalter nicht. */
        fun plugCandidates(all: List<HaEntity>, hints: List<String>, ownName: String = ""): List<HaEntity> =
            all.filter { it.domain == "switch" && (it.deviceClass == "outlet" || it.deviceClass.isEmpty()) && !isOwn(it, ownName) }
                .sortedWith(compareByDescending<HaEntity> { e -> hints.count { h -> h.isNotBlank() && (e.name.contains(h, true) || e.entityId.contains(h, true)) } +
                        (if (e.deviceClass == "outlet" || plugWords.any { e.name.contains(it, true) || e.entityId.contains(it, true) }) 2 else 0) }
                    .thenBy { it.state == "unavailable" }
                    .thenBy { it.name.lowercase() })

        /** Die Steckdose, die fast sicher gemeint ist: Steckdose im selben Raum oder mit „Tablet/Handy“ im Namen. */
        fun bestPlug(candidates: List<HaEntity>, hints: List<String>): HaEntity? = candidates.firstOrNull { e ->
            (e.deviceClass == "outlet" || plugWords.any { e.name.contains(it, true) || e.entityId.contains(it, true) }) &&
                hints.any { h -> h.isNotBlank() && (e.name.contains(h, true) || e.entityId.contains(h, true)) }
        }

        /** Leistungs-Sensoren in W/kW für den PV-Überschuss; Einspeisung/Überschuss zuerst, eigene nicht. */
        fun powerCandidates(all: List<HaEntity>, ownName: String = ""): List<HaEntity> =
            all.filter { it.domain == "sensor" && (it.unit == "W" || it.unit == "kW" || it.deviceClass == "power") && !isOwn(it, ownName) }
                .sortedWith(compareByDescending<HaEntity> { e ->
                    listOf("einspeis", "überschuss", "ueberschuss", "surplus", "export", "grid", "netz", "pv", "solar").count { e.name.contains(it, true) || e.entityId.contains(it, true) }
                }.thenBy { it.state == "unavailable" }.thenBy { it.name.lowercase() })
    }
}
