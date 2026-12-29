package de.phonerevive.core

import de.phonerevive.core.compute.BoincRpcClient
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Prüft den RPC-Client gegen einen echten BOINC-Client. Läuft nur, wenn BOINC_BIN gesetzt ist,
 * z. B. `BOINC_BIN=/usr/bin/boinc gradle :core:test`.
 */
class RealBoincTest {
    @Test
    fun talksToRealClient() {
        val bin = System.getenv("BOINC_BIN")
        assumeTrue("BOINC_BIN nicht gesetzt", !bin.isNullOrEmpty() && File(bin).canExecute())
        val dir = Files.createTempDirectory("boinc").toFile()
        val password = "test-secret-123"
        File(dir, "gui_rpc_auth.cfg").writeText(password)
        val port = 31417
        val proc = ProcessBuilder(bin, "--dir", dir.absolutePath, "--gui_rpc_port", port.toString(), "--no_gpus", "--redirectio")
            .redirectErrorStream(true).start()
        try {
            val rpc = BoincRpcClient(port = port, password = password)
            var connected = false
            for (i in 0 until 40) {
                try { rpc.connect(); connected = true; break } catch (e: Exception) { Thread.sleep(250) }
            }
            assertTrue("BOINC-Client nicht erreichbar", connected)
            rpc.setRunMode("never")
            assertEquals("never", rpc.status().runMode)
            rpc.setRunMode("always")
            assertEquals("always", rpc.status().runMode)
            rpc.setNetworkMode("auto")
            rpc.setCpuPercent(50)
            // Gibt es nur in Android-Builds; Linux-Clients ab 8.x lehnen es mit <error> ab
            runCatching { rpc.reportDeviceStatus(onAc = true, chargePct = 70, tempC = 31f, userActive = false, deviceName = "test") }
            assertTrue(rpc.projectUrls().isEmpty())
            val wrong = BoincRpcClient(port = port, password = "falsch")
            assertTrue("Falsches Passwort muss scheitern", runCatching { wrong.connect() }.isFailure)
            rpc.quit()
            assertTrue("BOINC beendet sich nach quit", proc.waitFor(15, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            proc.destroy()
            dir.deleteRecursively()
        }
    }
}
