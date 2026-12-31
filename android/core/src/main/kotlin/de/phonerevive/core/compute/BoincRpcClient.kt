package de.phonerevive.core.compute

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/** Ein BOINC-Projekt, das nach aktuellem Stand ARM/Android-Arbeitspakete verteilt. */
data class BoincProject(val id: String, val name: String, val url: String, val description: String)

object BoincProjects {
    val ALL = listOf(
        BoincProject("einstein", "Einstein@Home", "https://einsteinathome.org/", "Suche nach Gravitationswellen und Pulsaren"),
        BoincProject("wcg", "World Community Grid", "https://www.worldcommunitygrid.org/", "Medizinische Forschung (u. a. Krebs bei Kindern)"),
        BoincProject("asteroids", "Asteroids@Home", "https://asteroidsathome.net/boinc/", "Form und Rotation von Asteroiden"),
        BoincProject("scienceunited", "Science United", "https://scienceunited.org/", "Verteilt automatisch auf passende Projekte"),
    )

    fun byId(id: String) = ALL.firstOrNull { it.id == id }
}

data class BoincStatus(
    val runMode: String,
    val suspendReason: Int,
    val activeTasks: Int,
    val avgProgress: Float,
    val totalCredit: Double,
    val projects: List<String>,
)

/**
 * Client für das GUI-RPC-Protokoll des BOINC-Clients (TCP, XML, Nachrichtenende 0x03).
 * Der BOINC-Client läuft als eigener Prozess und lauscht nur auf localhost.
 */
class BoincRpcClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 31416,
    private val password: String,
    private val timeoutMs: Int = 10_000,
) : AutoCloseable {
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null

    val isOpen: Boolean get() = socket?.isConnected == true && socket?.isClosed == false

    fun connect() {
        close()
        val s = Socket()
        s.connect(InetSocketAddress(host, port), timeoutMs)
        s.soTimeout = timeoutMs
        socket = s; input = s.getInputStream(); output = s.getOutputStream()
        authorize()
    }

    private fun authorize() {
        val nonce = tag(request("<auth1/>"), "nonce") ?: throw IOException("BOINC: keine Nonce erhalten")
        val reply = request("<auth2>\n<nonce_hash>${md5(nonce + password)}</nonce_hash>\n</auth2>")
        if (!reply.contains("<authorized/>")) throw IOException("BOINC: Anmeldung abgelehnt")
    }

    @Synchronized
    fun request(body: String): String {
        val out = output ?: throw IOException("BOINC: nicht verbunden")
        out.write("<boinc_gui_rpc_request>\n$body\n</boinc_gui_rpc_request>\n\u0003".toByteArray())
        out.flush()
        val buf = ByteArrayOutputStream()
        val inp = input!!
        while (true) {
            val b = inp.read()
            if (b < 0) throw IOException("BOINC: Verbindung beendet")
            if (b == 3) break
            buf.write(b)
            if (buf.size() > 4 * 1024 * 1024) throw IOException("BOINC: Antwort zu groß")
        }
        val reply = buf.toString("UTF-8")
        if (reply.contains("<error>")) throw IOException("BOINC: ${tag(reply, "error")}")
        return reply
    }

    /** "always", "never" oder "auto". */
    fun setRunMode(mode: String) { request("<set_run_mode>\n<$mode/>\n<duration>0</duration>\n</set_run_mode>") }

    /** HTTP-Proxy für die Projekt-Server setzen ("" schaltet ihn ab). */
    fun setProxy(hostPort: String) {
        val host = hostPort.substringBeforeLast(':').trim()
        val port = hostPort.substringAfterLast(':', "3128").trim().toIntOrNull() ?: 3128
        val use = if (host.isNotEmpty()) "<use_http_proxy/>\n" else ""
        request("<set_proxy_settings>\n<proxy_info>\n$use<http_server_name>${escape(host)}</http_server_name>\n" +
            "<http_server_port>$port</http_server_port>\n<http_user_name></http_user_name>\n<http_user_passwd></http_user_passwd>\n" +
            "<no_proxy></no_proxy>\n</proxy_info>\n</set_proxy_settings>")
    }

    fun setNetworkMode(mode: String) { request("<set_network_mode>\n<$mode/>\n<duration>0</duration>\n</set_network_mode>") }

    /** Begrenzt die genutzten Kerne. Alle sonstigen Sperren übernimmt die App selbst. */
    fun setCpuPercent(percent: Int) {
        request(
            "<set_global_prefs_override>\n<global_preferences>\n" +
                "<max_ncpus_pct>${percent.coerceIn(1, 100)}</max_ncpus_pct>\n<cpu_usage_limit>100</cpu_usage_limit>\n" +
                "<run_on_batteries>1</run_on_batteries>\n<run_if_user_active>1</run_if_user_active>\n" +
                "<suspend_cpu_usage>0</suspend_cpu_usage>\n<battery_charge_min_pct>0</battery_charge_min_pct>\n" +
                "<battery_max_temperature>60</battery_max_temperature>\n<network_wifi_only>1</network_wifi_only>\n" +
                "</global_preferences>\n</set_global_prefs_override>",
        )
        request("<read_global_prefs_override/>")
    }

    /** Auf Android braucht der BOINC-Client regelmäßig Gerätedaten von der Oberfläche. */
    fun reportDeviceStatus(onAc: Boolean, chargePct: Int, tempC: Float, userActive: Boolean, deviceName: String) {
        request(
            "<report_device_status>\n<device_status>\n<on_ac_power>${if (onAc) 1 else 0}</on_ac_power>\n" +
                "<on_usb_power>0</on_usb_power>\n<battery_charge_pct>$chargePct</battery_charge_pct>\n" +
                "<battery_state>${if (onAc) 2 else 3}</battery_state>\n" +
                "<battery_temperature_celsius>${if (tempC.isNaN()) 25 else tempC.toInt()}</battery_temperature_celsius>\n" +
                "<wifi_online>1</wifi_online>\n<user_active>${if (userActive) 1 else 0}</user_active>\n" +
                "<device_name>${escape(deviceName)}</device_name>\n</device_status>\n</report_device_status>",
        )
    }

    /** Meldet das Gerät mit einem Konto-Schlüssel (aus dem Projektprofil) bei einem Projekt an. */
    fun attachProject(url: String, authenticator: String, name: String) {
        request("<project_attach>\n<project_url>${escape(url)}</project_url>\n<authenticator>${escape(authenticator)}</authenticator>\n<project_name>${escape(name)}</project_name>\n</project_attach>")
    }

    /** Holt den Konto-Schlüssel über E-Mail und Passwort. Wartet bis zu 60 s auf das Projekt. */
    fun lookupAccount(url: String, email: String, password: String): String {
        val hash = md5(password + email.lowercase())
        request("<lookup_account>\n<url>${escape(url)}</url>\n<email_addr>${escape(email)}</email_addr>\n<passwd_hash>$hash</passwd_hash>\n" +
            "<ldap_auth>0</ldap_auth>\n<server_assigned_cookie>0</server_assigned_cookie>\n<server_cookie></server_cookie>\n</lookup_account>")
        repeat(60) {
            Thread.sleep(1000)
            val r = request("<lookup_account_poll/>")
            val code = tag(r, "error_num")?.toIntOrNull() ?: 0
            if (code == -204) return@repeat // ERR_IN_PROGRESS
            tag(r, "authenticator")?.let { return it }
            if (code != 0) throw IOException("BOINC: Konto nicht gefunden (Fehler $code)")
        }
        throw IOException("BOINC: Zeitüberschreitung bei der Kontosuche")
    }

    fun projectUrls(): List<String> = blocks(request("<get_project_status/>"), "project").mapNotNull { tag(it, "master_url") }

    fun status(): BoincStatus {
        val cc = request("<get_cc_status/>")
        val results = blocks(request("<get_results>\n<active_only>1</active_only>\n</get_results>"), "result")
        val projects = blocks(request("<get_project_status/>"), "project")
        val progress = results.mapNotNull { tag(it, "fraction_done")?.toFloatOrNull() }
        return BoincStatus(
            runMode = when (tag(cc, "task_mode")) { "1" -> "always"; "2" -> "auto"; "3" -> "never"; else -> "?" },
            suspendReason = tag(cc, "task_suspend_reason")?.toIntOrNull() ?: 0,
            activeTasks = results.count { it.contains("<active_task>") },
            avgProgress = if (progress.isEmpty()) 0f else progress.average().toFloat(),
            totalCredit = projects.sumOf { tag(it, "user_total_credit")?.toDoubleOrNull() ?: 0.0 },
            projects = projects.mapNotNull { tag(it, "project_name") },
        )
    }

    fun quit() { runCatching { request("<quit/>") } }

    override fun close() {
        runCatching { socket?.close() }
        socket = null; input = null; output = null
    }

    companion object {
        fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun tag(xml: String, name: String): String? {
            val m = Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return null
            return m.groupValues[1].trim()
        }

        fun blocks(xml: String, name: String): List<String> =
            Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()

        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
