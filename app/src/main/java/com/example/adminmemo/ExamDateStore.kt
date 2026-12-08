package com.example.adminmemo

import android.content.Context
import com.google.gson.Gson
import java.io.File

/**
 * 1차·2차 시험일을 폰과 태블릿이 나눠 쓰게 한다.
 * 실제로 읽는 값은 AppPrefs이고, exam_dates.json은 기기 사이를 오가는 전달용 파일이다.
 *
 * 합치는 규칙(기기마다):
 * - 이 기기 값이 없으면 다른 기기 값을 그대로 쓴다.
 * - 마지막으로 서로 맞춘 값에서 이 기기가 바뀐 적이 없으면, 다른 기기가 바꾼 값을 그대로 따른다.
 * - 이 기기도 바꿨는데 다른 기기 값과 다르면 충돌이다. 사용자에게 어느 쪽을 따를지 묻는다.
 */
object ExamDateStore {
    const val FILE = "exam_dates.json"
    private const val PREFS = "exam_date_sync"
    private const val UNKNOWN = -1L
    private val gson = Gson()

    private class Book(
        var exam1: Long = 0L,
        var exam2: Long = 0L,
        var at: Long = 0L
    )

    /** 충돌한 항목. [mine]은 이 기기 값, [other]는 다른 기기 값(밀리초). */
    data class Conflict(val round: Int, val mine: Long, val other: Long)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE)

    private fun parse(json: String): Book {
        if (json.isBlank()) return Book()
        return try {
            gson.fromJson(json, Book::class.java) ?: Book()
        } catch (_: Exception) {
            Book()
        }
    }

    private fun readFile(context: Context): Book? {
        val f = file(context)
        return if (f.exists()) parse(f.readText(Charsets.UTF_8)) else null
    }

    fun isHollowJson(json: String): Boolean {
        val b = parse(json)
        return b.exam1 <= 0L && b.exam2 <= 0L
    }

    /** 나중에 쓴 쪽이 이긴다. 어느 쪽이 비어 있으면 다른 쪽을 쓴다. */
    fun mergeCloudJson(localJson: String, cloudJson: String): String {
        val a = parse(localJson)
        val b = parse(cloudJson)
        val aEmpty = a.exam1 <= 0L && a.exam2 <= 0L
        val bEmpty = b.exam1 <= 0L && b.exam2 <= 0L
        val out = when {
            aEmpty && !bEmpty -> b
            bEmpty && !aEmpty -> a
            b.at > a.at -> b
            else -> a
        }
        return gson.toJson(out)
    }

    private fun base(context: Context, round: Int): Long = prefs(context).getLong("base$round", UNKNOWN)

    private fun setBase(context: Context, round: Int, v: Long) {
        prefs(context).edit().putLong("base$round", v).apply()
    }

    private fun mine(context: Context, round: Int): Long =
        if (round == 1) AppPrefs.getExam1DateMillis(context) else AppPrefs.getExam2DateMillis(context)

    /**
     * 이 기기 값을 전달 파일에 쓴다. [byUser]면 사용자가 방금 정한 값이라 가장 최신으로 치고 기준값으로 삼는다.
     * 아니면(처음 올릴 때) 가장 오래된 값으로 올려, 다른 기기의 값과 다르면 충돌로 묻게 한다.
     */
    private fun writeFromPrefs(context: Context, byUser: Boolean) {
        val book = Book(
            exam1 = AppPrefs.getExam1DateMillis(context),
            exam2 = AppPrefs.getExam2DateMillis(context),
            at = if (byUser) System.currentTimeMillis() else 1L
        )
        file(context).writeText(gson.toJson(book), Charsets.UTF_8)
        if (byUser) {
            setBase(context, 1, book.exam1)
            setBase(context, 2, book.exam2)
            FirebaseSyncManager.notifyProgressChanged(context)
        }
    }

    /** 이 기기에서 시험일을 바꿨을 때 부른다. 전달 파일을 갱신하고 동기화를 알린다. */
    fun publish(context: Context) {
        synchronized(this) { writeFromPrefs(context, byUser = true) }
    }

    /**
     * 전달 파일과 이 기기 값을 맞춘다. 조용히 따라갈 수 있는 것은 따라가고, 충돌은 건드리지 않는다.
     * 동기화로 파일이 바뀐 직후와 홈 화면에서 부른다.
     */
    @Synchronized
    fun reconcile(context: Context) {
        val shared = readFile(context)
        val hasMine = AppPrefs.getExam1DateMillis(context) > 0L || AppPrefs.getExam2DateMillis(context) > 0L
        if (shared == null || (shared.exam1 <= 0L && shared.exam2 <= 0L)) {
            // 아직 아무도 올리지 않았다면 이 기기 값을 올린다.
            if (hasMine) writeFromPrefs(context, byUser = false)
            return
        }
        var needPublish = false
        for (round in 1..2) {
            val f = if (round == 1) shared.exam1 else shared.exam2
            val p = mine(context, round)
            val b = base(context, round)
            when {
                p == f -> setBase(context, round, p)
                f <= 0L -> needPublish = needPublish || p > 0L
                p <= 0L || p == b -> {
                    adopt(context, round, f)
                    setBase(context, round, f)
                }
                else -> Unit // 충돌: conflicts()가 알려 준다.
            }
        }
        if (needPublish) {
            // 파일에 없는 항목만 이 기기 값으로 채워 올린다. 이미 있는 값은 그대로 두고 시각도 바꾸지 않는다.
            val filled = Book(
                exam1 = if (shared.exam1 > 0L) shared.exam1 else mine(context, 1),
                exam2 = if (shared.exam2 > 0L) shared.exam2 else mine(context, 2),
                at = shared.at
            )
            file(context).writeText(gson.toJson(filled), Charsets.UTF_8)
        }
    }

    /** 이 기기와 다른 기기가 서로 다른 값을 갖고 있는 항목. 없으면 빈 목록. */
    @Synchronized
    fun conflicts(context: Context): List<Conflict> {
        val shared = readFile(context) ?: return emptyList()
        val out = mutableListOf<Conflict>()
        for (round in 1..2) {
            val f = if (round == 1) shared.exam1 else shared.exam2
            val p = mine(context, round)
            val b = base(context, round)
            if (f > 0L && p > 0L && p != f && p != b) out += Conflict(round, p, f)
        }
        return out
    }

    /** 다른 기기 값을 따른다. */
    @Synchronized
    fun followOther(context: Context) {
        val shared = readFile(context) ?: return
        for (c in conflicts(context)) {
            val f = if (c.round == 1) shared.exam1 else shared.exam2
            adopt(context, c.round, f)
            setBase(context, c.round, f)
        }
    }

    /** 이 기기 값을 지키고 다른 기기에도 이 값을 알린다. */
    fun keepMine(context: Context) {
        publish(context)
    }

    private fun adopt(context: Context, round: Int, millis: Long) {
        AppPrefs.setExamDateFromSync(context, round, millis)
    }
}
