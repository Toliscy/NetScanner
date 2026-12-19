package com.example.netscanner

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Πότε ήταν κάθε συσκευή συνδεδεμένη: διαστήματα (αρχή, τέλος) ανά IP, για τις τελευταίες 7 μέρες.
 * Αν μια συσκευή φανεί ξανά μέσα σε [gapMs] από την τελευταία φορά, το διάστημα συνεχίζεται.
 */
data class Presence(
    val lastScan: Long = 0,
    val lastIps: Set<String> = emptySet(),
    val intervals: Map<String, List<Pair<Long, Long>>> = emptyMap(),
)

class PresenceStore(context: Context) {

    private val prefs = context.getSharedPreferences("presence", Context.MODE_PRIVATE)

    fun load(networkId: String): Presence {
        val raw = prefs.getString(networkId, null) ?: return Presence()
        return runCatching {
            val root = JSONObject(raw)
            val ips = root.optJSONArray("lastIps") ?: JSONArray()
            val iv = root.optJSONObject("iv") ?: JSONObject()
            Presence(
                lastScan = root.optLong("lastScan"),
                lastIps = (0 until ips.length()).map { ips.getString(it) }.toSet(),
                intervals = iv.keys().asSequence().associateWith { ip ->
                    val arr = iv.getJSONArray(ip)
                    (0 until arr.length()).map { i ->
                        val pair = arr.getJSONArray(i)
                        pair.getLong(0) to pair.getLong(1)
                    }
                },
            )
        }.getOrDefault(Presence())
    }

    fun record(networkId: String, online: Set<String>, now: Long, gapMs: Long): Presence {
        val old = load(networkId)
        val map = old.intervals.toMutableMap()
        for (ip in online) {
            val list = map[ip].orEmpty().toMutableList()
            val last = list.lastOrNull()
            if (last != null && now - last.second <= gapMs) list[list.lastIndex] = last.first to now
            else list += now to now
            map[ip] = list
        }
        val cutoff = now - 7L * 24 * 60 * 60 * 1000
        val pruned = map.mapValues { (_, list) -> list.filter { it.second >= cutoff } }.filterValues { it.isNotEmpty() }
        val presence = Presence(now, online, pruned)
        save(networkId, presence)
        return presence
    }

    private fun save(networkId: String, p: Presence) {
        val iv = JSONObject()
        p.intervals.forEach { (ip, list) ->
            iv.put(ip, JSONArray().apply { list.forEach { put(JSONArray().put(it.first).put(it.second)) } })
        }
        val root = JSONObject()
            .put("lastScan", p.lastScan)
            .put("lastIps", JSONArray(p.lastIps.toList()))
            .put("iv", iv)
        prefs.edit().putString(networkId, root.toString()).apply()
    }
}
