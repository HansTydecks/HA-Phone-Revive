package de.phonerevive.core

import de.phonerevive.core.ha.HaSetupClient
import de.phonerevive.core.ha.HaSetupClient.HaEntity
import org.junit.Test
import org.junit.Assert.assertEquals

class HaSetupCandidatesTest {
    private val all = listOf(
        HaEntity("switch.kaffeemaschine", "Kaffeemaschine", "", "", "off"),
        HaEntity("switch.steckdose_kuche_tablet", "Steckdose Küche Tablet", "", "", "off"),
        HaEntity("switch.kuche_assistent_kamera_aktiv", "Kamera aktiv", "", "", "unavailable"),
        HaEntity("switch.kuche_assistent_barcode_scanner", "Küche Assistent Barcode-Scanner", "", "", "on"),
        HaEntity("sensor.kuche_assistent_pv_uberschuss", "PV-Überschuss Leistung", "W", "power", "unavailable"),
        HaEntity("sensor.netzeinspeisung", "Netzeinspeisung", "W", "power", "850"),
        HaEntity("sensor.hausverbrauch", "Hausverbrauch", "W", "power", "400"),
    )

    @Test fun ownEntitiesAreSkippedAndMatchingPlugComesFirst() {
        val hints = listOf("Küche", "Küche Assistent", "tablet")
        val plugs = HaSetupClient.plugCandidates(all, hints, "Küche Assistent")
        assertEquals(listOf("switch.steckdose_kuche_tablet", "switch.kaffeemaschine"), plugs.map { it.entityId })
        assertEquals("switch.steckdose_kuche_tablet", HaSetupClient.bestPlug(plugs, hints)?.entityId)
    }

    @Test fun noPlugIsGuessedWithoutAHint() {
        val plugs = HaSetupClient.plugCandidates(all.filter { it.entityId == "switch.kaffeemaschine" }, listOf("Flur"), "Flur Panel")
        assertEquals(null, HaSetupClient.bestPlug(plugs, listOf("Flur")))
    }

    @Test fun surplusSensorBeforeOtherPowerSensors() {
        val p = HaSetupClient.powerCandidates(all, "Küche Assistent")
        assertEquals(listOf("sensor.netzeinspeisung", "sensor.hausverbrauch"), p.map { it.entityId })
        assertEquals("kuche_assistent", HaSetupClient.slugify("Küche Assistent"))
    }
}
