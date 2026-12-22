package ua.den.mustmonitor

/**
 * Averages over the current outage (since the grid went off): load, battery drain, energy and charge used.
 * After an app restart in the middle of an outage the part already in history is counted too.
 *
 * Published while the grid is off (and on the poll where it comes back, so the "grid is back" message has them):
 *  must_outage_load_avg_watts, must_outage_drain_avg_watts, must_outage_energy_wh, must_outage_soc_used_percent.
 */
object Outage {
    /** Runtime switches from the 10-minute window to the outage average once the outage is this long. */
    const val MIN_SPAN_MS = 10 * 60_000L
    private const val MIN_REPORT_MS = 60_000L
    private const val MAX_STEP_MS = 60_000L
    private const val HISTORY_GAP_S = 95.0

    private var key = 0L
    private var lastUptime = -1L
    private var loadWs = 0.0
    private var loadMs = 0L
    private var drainWs = 0.0
    private var drainMs = 0L
    private var socStart = Double.NaN

    @Synchronized
    fun reset() {
        key = 0; lastUptime = -1
        loadWs = 0.0; loadMs = 0; drainWs = 0.0; drainMs = 0
        socStart = Double.NaN
    }

    /**
     * @param gridSince wall ms when the grid went off ([State.gridSince])
     * @return average battery drain over the outage (W) once it lasts [MIN_SPAN_MS], else null
     */
    @Synchronized
    fun apply(
        out: MutableMap<String, Double>, uptime: Long, gridOn: Boolean?, gridSince: Long,
        history: () -> List<DoubleArray> = State::historySnapshot,
    ): Double? {
        if (gridOn != false || gridSince <= 0) {
            if (key != 0L) reset()
            return null
        }
        val load = out["must_load_power_watts"]?.takeUnless { it.isNaN() }
        val drain = out["must_battery_charge_power_watts"]?.takeUnless { it.isNaN() }?.let { (-it).coerceAtLeast(0.0) }
        val soc = out["must_battery_soc_percent"]?.takeUnless { it.isNaN() }
        if (key != gridSince) {
            reset()
            key = gridSince
            seed(history(), gridSince / 1000.0, out["must_battery_soc_energy_percent"] != null)
            if (socStart.isNaN()) soc?.let { socStart = it }
        } else {
            val dt = uptime - lastUptime
            if (lastUptime >= 0 && dt in 1..MAX_STEP_MS) {
                load?.let { loadWs += it * dt / 1000.0; loadMs += dt }
                drain?.let { drainWs += it * dt / 1000.0; drainMs += dt }
            }
        }
        lastUptime = uptime

        if (loadMs >= MIN_REPORT_MS) out["must_outage_load_avg_watts"] = loadWs / (loadMs / 1000.0)
        if (drainMs >= MIN_REPORT_MS) {
            out["must_outage_drain_avg_watts"] = drainWs / (drainMs / 1000.0)
            out["must_outage_energy_wh"] = drainWs / 3600.0
        }
        if (soc != null && !socStart.isNaN()) out["must_outage_soc_used_percent"] = socStart - soc
        return if (drainMs >= MIN_SPAN_MS) drainWs / (drainMs / 1000.0) else null
    }

    /** History rows are 30 s averages; each one covers the time since the previous row. */
    private fun seed(rows: List<DoubleArray>, fromS: Double, energySoc: Boolean) {
        val keys = State.historyKeys
        val iL = keys.indexOf("must_load_power_watts") + 1
        val iC = keys.indexOf("must_battery_charge_power_watts") + 1
        val iS = keys.indexOf(if (energySoc) "must_battery_soc_energy_percent" else "must_battery_soc_estimate_percent") + 1
        var prev = Double.NaN
        for (r in rows) {
            val ts = r[0]
            if (ts < fromS) continue
            if (socStart.isNaN() && iS > 0 && !r[iS].isNaN()) socStart = r[iS]
            if (!prev.isNaN() && ts - prev <= HISTORY_GAP_S) {
                val dtMs = ((ts - prev) * 1000).toLong()
                if (iL > 0 && !r[iL].isNaN()) { loadWs += r[iL] * dtMs / 1000.0; loadMs += dtMs }
                if (iC > 0 && !r[iC].isNaN()) { drainWs += (-r[iC]).coerceAtLeast(0.0) * dtMs / 1000.0; drainMs += dtMs }
            }
            prev = ts
        }
    }
}
