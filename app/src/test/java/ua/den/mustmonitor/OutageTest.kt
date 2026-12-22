package ua.den.mustmonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OutageTest {
    private val since = 1_800_000_000_000L

    @Before fun setUp() = Outage.reset()

    private fun v(load: Double, charge: Double, soc: Double = 80.0) = mutableMapOf(
        "must_load_power_watts" to load, "must_battery_charge_power_watts" to charge, "must_battery_soc_percent" to soc,
        "must_battery_soc_energy_percent" to soc,
    )

    @Test fun nothingWhileGridOn() {
        val out = v(300.0, -400.0)
        assertNull(Outage.apply(out, 0, true, since) { emptyList() })
        assertNull(out["must_outage_load_avg_watts"])
    }

    @Test fun averagesSinceOutageStart() {
        var out = v(100.0, -150.0)
        var drain: Double? = null
        // 10 min at 100 W, then 10 min at 500 W (kettle-ish), 5 s polls
        for (i in 0..240) {
            val load = if (i < 120) 100.0 else 500.0
            out = v(load, -(load + 50), 80.0 - i * 0.1)
            drain = Outage.apply(out, i * 5000L, false, since) { emptyList() }
        }
        assertEquals(300.0, out["must_outage_load_avg_watts"]!!, 5.0)
        assertEquals(350.0, drain!!, 5.0)
        assertEquals(24.0, out["must_outage_soc_used_percent"]!!, 0.01)
        assertEquals(350.0 * 20 / 60, out["must_outage_energy_wh"]!!, 3.0)
    }

    @Test fun noRuntimeBasisInFirstMinutes() {
        var drain: Double? = 0.0
        for (i in 0..60) drain = Outage.apply(v(200.0, -250.0), i * 5000L, false, since) { emptyList() }
        assertNull(drain)   // 5 min < MIN_SPAN
    }

    @Test fun seedsFromHistoryAfterRestart() {
        val keys = State.historyKeys
        fun row(ts: Long, load: Double, charge: Double, soc: Double) = DoubleArray(keys.size + 1) { Double.NaN }.also {
            it[0] = ts.toDouble()
            it[keys.indexOf("must_load_power_watts") + 1] = load
            it[keys.indexOf("must_battery_charge_power_watts") + 1] = charge
            it[keys.indexOf("must_battery_soc_energy_percent") + 1] = soc
        }
        val s0 = since / 1000
        val rows = listOf(row(s0 - 30, 900.0, 500.0, 60.0)) + (0..40).map { row(s0 + it * 30L, 200.0, -260.0, 90.0 - it * 0.25) }
        val out = v(200.0, -260.0, 79.0)
        val drain = Outage.apply(out, 0, false, since) { rows }
        assertEquals(200.0, out["must_outage_load_avg_watts"]!!, 0.01)
        assertEquals(260.0, drain!!, 0.01)       // 20 min from history
        assertEquals(11.0, out["must_outage_soc_used_percent"]!!, 0.01)
    }

    @Test fun resetsWhenGridReturnsAndNewOutageStartsFresh() {
        for (i in 0..30) Outage.apply(v(500.0, -550.0), i * 5000L, false, since) { emptyList() }
        Outage.apply(v(0.0, 300.0), 200_000, true, since) { emptyList() }
        val out = v(100.0, -150.0)
        Outage.apply(out, 300_000, false, since + 3_600_000) { emptyList() }
        assertNull(out["must_outage_load_avg_watts"])
        assertTrue(out["must_outage_soc_used_percent"] == 0.0)
    }

    @Test fun runtimeUsesOutageAverage() {
        Battery.resetState()
        val prefs = FakePrefs().apply { saveSocEnergy(60.0, 0) }
        val out = mutableMapOf("must_battery_soc_percent" to 60.0, "must_battery_charge_power_watts" to -1000.0)
        Battery.estimates(prefs, out, 0, outageDrain = 250.0)
        assertEquals(0.5 * 3000 / 250.0 * 3600, out["must_battery_runtime_seconds"]!!, 1.0)
        assertEquals(1.0, out["must_battery_runtime_basis"]!!, 0.0)
    }
}
