package de.phonerevive.core.battery

import de.phonerevive.core.util.Log

/** Führt Befehle mit Root-Rechten aus (auf Android über `su`). */
interface RootShell {
    val available: Boolean
    /** Führt [command] aus und gibt Exit-Code und Ausgabe zurück. */
    fun exec(command: String): Pair<Int, String>
}

/** Ein Kernel-Schalter, der das Laden unterbricht. */
data class ChargeSwitch(val path: String, val enableValue: String, val disableValue: String) {
    override fun toString() = "$path ($enableValue/$disableValue)"
}

/**
 * Schaltet das Laden über sysfs-Knoten ab. Welche Knoten es gibt, hängt vom Gerät ab.
 * Die Liste ist an ACC (Advanced Charging Controller) angelehnt und deckt Qualcomm, MediaTek,
 * Samsung, Huawei, Sony und Pixel ab.
 */
class RootChargeControl(private val shell: RootShell) {
    companion object {
        private const val TAG = "RootCharge"

        val CANDIDATES = listOf(
            ChargeSwitch("/sys/class/power_supply/battery/input_suspend", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/battery/battery_charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/battery/charge_disable", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/store_mode", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/batt_slate_mode", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/stop_charging", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/op_disable_charge", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/mmi_charging_enable", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/battery/charge_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/battery/disable_charger", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/bms/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/main/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/dc/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/power_supply/usb/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/class/qcom-battery/input_suspend", "0", "1"),
            ChargeSwitch("/sys/class/qcom-battery/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/devices/platform/battery/ChargerEnable", "1", "0"),
            ChargeSwitch("/sys/devices/platform/mt-battery/disable_charger", "0", "1"),
            ChargeSwitch("/proc/mtk_battery_cmd/current_cmd", "0 0", "0 1"),
            ChargeSwitch("/sys/class/hw_power/charger/charge_data/enable_charger", "1", "0"),
            ChargeSwitch("/sys/devices/virtual/power_supply/battery/charging_enabled", "1", "0"),
            ChargeSwitch("/sys/kernel/debug/google_charger/chg_suspend", "0", "1"),
            ChargeSwitch("/sys/kernel/debug/google_charger/input_suspend", "0", "1"),
            ChargeSwitch("/sys/class/power_supply/battery/siop_level", "100", "0"),
        )
    }

    @Volatile var active: ChargeSwitch? = null
        private set

    /** Sucht vorhandene und beschreibbare Schalter. */
    fun findCandidates(): List<ChargeSwitch> {
        if (!shell.available) return emptyList()
        val (code, out) = shell.exec(CANDIDATES.joinToString("; ") { "[ -e ${it.path} ] && echo ${it.path}" } + "; true")
        if (code != 0 && out.isBlank()) return emptyList()
        val present = out.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return CANDIDATES.filter { it.path in present }
    }

    /**
     * Prüft die Kandidaten der Reihe nach: Laden abschalten, warten, nachsehen ob [isCharging] false meldet.
     * Funktioniert nur mit angeschlossenem Netzteil. Gibt den funktionierenden Schalter zurück.
     */
    fun detect(isCharging: () -> Boolean, settleMs: Long = 4000): ChargeSwitch? {
        if (!isCharging()) {
            Log.w(TAG, "Erkennung braucht ein ladendes Gerät")
            return null
        }
        for (c in findCandidates()) {
            write(c, c.disableValue)
            Thread.sleep(settleMs)
            val stopped = !isCharging()
            write(c, c.enableValue)
            if (stopped) {
                Log.i(TAG, "Ladeschalter gefunden: $c")
                active = c
                Thread.sleep(settleMs / 2)
                return c
            }
        }
        Log.w(TAG, "Kein funktionierender Ladeschalter gefunden")
        return null
    }

    fun use(switch: ChargeSwitch?) { active = switch }

    /** Laden erlauben oder unterbrechen. Gibt false zurück, wenn kein Schalter bekannt ist. */
    fun setCharging(enabled: Boolean): Boolean {
        val c = active ?: return false
        return write(c, if (enabled) c.enableValue else c.disableValue)
    }

    private fun write(c: ChargeSwitch, value: String): Boolean {
        val (code, out) = shell.exec("chmod u+w ${c.path} 2>/dev/null; echo '$value' > ${c.path}")
        if (code != 0) Log.w(TAG, "Schreiben auf ${c.path} fehlgeschlagen: $out")
        return code == 0
    }
}
