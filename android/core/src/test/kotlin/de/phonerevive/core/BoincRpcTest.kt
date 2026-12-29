package de.phonerevive.core

import de.phonerevive.core.compute.BoincRpcClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket

/** Nachgebauter BOINC-Client, der das GUI-RPC-Protokoll spricht. */
class BoincRpcTest {
    @Test fun authAndCommands() {
        val ss = ServerSocket(0)
        val received = ArrayList<String>()
        val t = Thread {
            val s = ss.accept()
            val inp = s.getInputStream(); val out = s.getOutputStream()
            while (true) {
                val buf = ByteArrayOutputStream()
                while (true) { val b = inp.read(); if (b < 0) return@Thread; if (b == 3) break; buf.write(b) }
                val req = buf.toString()
                received += req
                val body = when {
                    "<auth1/>" in req -> "<nonce>12345.6</nonce>"
                    "<auth2>" in req -> if (BoincRpcClient.md5("12345.6geheim") in req) "<authorized/>" else "<unauthorized/>"
                    "<get_cc_status/>" in req -> "<cc_status><task_mode>1</task_mode><task_suspend_reason>0</task_suspend_reason></cc_status>"
                    "<get_results>" in req -> "<results><result><fraction_done>0.25</fraction_done><active_task></active_task></result><result><fraction_done>0.75</fraction_done></result></results>"
                    "<get_project_status/>" in req -> "<projects><project><project_name>Einstein@Home</project_name><master_url>https://einsteinathome.org/</master_url><user_total_credit>1500.5</user_total_credit></project></projects>"
                    else -> "<success/>"
                }
                out.write("<boinc_gui_rpc_reply>\n$body\n</boinc_gui_rpc_reply>\n\u0003".toByteArray()); out.flush()
            }
        }
        t.start()
        val c = BoincRpcClient(port = ss.localPort, password = "geheim")
        c.connect()
        c.setRunMode("always")
        c.setCpuPercent(50)
        val st = c.status()
        assertEquals("always", st.runMode)
        assertEquals(1, st.activeTasks)
        assertEquals(0.5f, st.avgProgress, 0.001f)
        assertEquals(1500.5, st.totalCredit, 0.001)
        assertEquals(listOf("https://einsteinathome.org/"), c.projectUrls())
        assertTrue(received.any { "<set_run_mode>\n<always/>" in it })
        assertTrue(received.any { "<max_ncpus_pct>50</max_ncpus_pct>" in it })
        c.close(); ss.close()
    }
}
