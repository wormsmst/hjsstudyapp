package com.example.adminmemo

import android.content.Context
import com.google.gson.Gson
import java.io.File

data class OutlineScanSnap(
    val subject: String = "",
    val queueIds: List<String> = emptyList(),
    val index: Int = 0,
    val startedAt: Long = 0L,
    val date: String = "",
    val finished: Boolean = false,
    val updatedAt: Long = 0L
)

object OutlineScanSessionStore {
    const val FILE = "outline_scan_session.json"
    private val gson = Gson()

    private fun file(context: Context) = File(context.filesDir, FILE)

    fun parse(json: String): OutlineScanSnap? {
        if (json.isBlank()) return null
        return try {
            gson.fromJson(json, OutlineScanSnap::class.java)
        } catch (_: Exception) {
            null
        }
    }

    fun load(context: Context): OutlineScanSnap? {
        val f = file(context)
        if (!f.exists()) return null
        return parse(f.readText(Charsets.UTF_8))
    }

    fun save(context: Context, snap: OutlineScanSnap) {
        val out = snap.copy(
            date = snap.date.ifBlank { TodayTtsStore.todayKey() },
            updatedAt = System.currentTimeMillis()
        )
        file(context).writeText(gson.toJson(out), Charsets.UTF_8)
        FirebaseSyncManager.notifyProgressChanged(context)
    }

    fun markFinished(context: Context) {
        val cur = load(context)
        save(
            context,
            (cur ?: OutlineScanSnap(date = TodayTtsStore.todayKey())).copy(finished = true)
        )
    }

    fun unfinished(snap: OutlineScanSnap?): Boolean {
        if (snap == null || snap.finished) return false
        if (snap.queueIds.isEmpty()) return false
        return snap.index in snap.queueIds.indices
    }

    fun isToday(snap: OutlineScanSnap): Boolean =
        snap.date == TodayTtsStore.todayKey()

    fun remaining(snap: OutlineScanSnap?): Int {
        if (!unfinished(snap) || snap == null) return 0
        return (snap.queueIds.size - snap.index).coerceAtLeast(0)
    }

    fun mergeCloudJson(localJson: String, cloudJson: String): String {
        val today = TodayTtsStore.todayKey()
        fun todayOf(json: String): OutlineScanSnap? {
            val snap = parse(json) ?: return null
            return if (snap.date == today) snap else null
        }
        val a = todayOf(localJson)
        val b = todayOf(cloudJson)
        val pick = when {
            a == null -> b
            b == null -> a
            else -> pickToday(a, b)
        }
        return if (pick == null) "" else gson.toJson(pick)
    }

    private fun pickToday(a: OutlineScanSnap, b: OutlineScanSnap): OutlineScanSnap {
        if (canonicalizeSubject(a.subject) != canonicalizeSubject(b.subject)) {
            return if (a.updatedAt >= b.updatedAt) a else b
        }
        if (a.finished && !b.finished) {
            return if (b.updatedAt > a.updatedAt) b else a
        }
        if (b.finished && !a.finished) {
            return if (a.updatedAt > b.updatedAt) a else b
        }
        if (a.index != b.index) return if (a.index >= b.index) a else b
        if (a.finished != b.finished) return if (a.finished) a else b
        return if (a.updatedAt >= b.updatedAt) a else b
    }

    fun isHollowJson(json: String): Boolean {
        if (json.isBlank()) return true
        val snap = parse(json) ?: return true
        return !snap.finished && snap.queueIds.isEmpty()
    }
}
