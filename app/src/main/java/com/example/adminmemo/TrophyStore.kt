package com.example.adminmemo

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 트로피. 한 번 얻으면 사라지지 않는다.
 * 누적 인출·달성도·안정권·연속 학습·사례 인출·모의고사 묶음을 지금 있는 기록으로 판정하고, 처음 열 때는 이미 해낸 만큼 조용히 채운다.
 */
object TrophyStore {

    enum class Group(val title: String, val unit: String) {
        RECALL("누적 인출", "회"),
        ACHIEVE("달성도", "%"),
        STABLE("안정권 장", "장"),
        STREAK("연속 학습", "일"),
        CASE("사례 인출", "회"),
        MOCK("모의고사", "회")
    }

    data class Trophy(val group: Group, val need: Int) {
        val id: String get() = "${group.name.lowercase(Locale.US)}_$need"
        val label: String get() = "$need${group.unit}"
        val title: String get() = "${group.title} $label"
    }

    data class Progress(val group: Group, val now: Int, val trophies: List<Trophy>) {
        val next: Trophy? get() = trophies.firstOrNull { it.need > now }
    }

    private const val PREFS = "trophy_store"
    private const val KEY_INIT = "init"
    private const val KEY_INIT_CASE_MOCK = "init_case_mock"
    private const val KEY_BEST_STREAK = "best_streak"
    private const val KEY_RUN_LEN = "run_len"
    private const val KEY_RUN_END = "run_end"
    private const val PREFIX = "got_"

    private val steps = mapOf(
        Group.RECALL to listOf(10, 50, 100, 300, 500, 700, 1000, 1500, 2000, 2500, 3000),
        Group.ACHIEVE to (1..20).map { it * 5 },
        Group.STABLE to listOf(10, 30, 60, 100, 150, 200, 250, 300, 350),
        Group.STREAK to listOf(3, 7, 14, 30, 60, 100, 150, 200, 250, 300, 350, 400),
        Group.CASE to listOf(10, 30, 50, 100, 200, 300, 500, 800, 1200, 2000),
        Group.MOCK to listOf(1, 3, 5, 10, 20, 30, 50, 75, 100, 150)
    )

    val all: List<Trophy> = Group.values().flatMap { g -> steps.getValue(g).map { Trophy(g, it) } }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun count(context: Context): Int =
        prefs(context).all.keys.count { it.startsWith(PREFIX) }

    fun earnedAt(context: Context, trophy: Trophy): Long? {
        val p = prefs(context)
        val key = PREFIX + trophy.id
        return if (p.contains(key)) p.getLong(key, 0L) else null
    }

    fun dateLabel(millis: Long): String =
        SimpleDateFormat("M월 d일", Locale.KOREA).format(Date(millis))

    private fun totalRecalls(context: Context): Int =
        RecallStore.allRecallCounts(context)
            .filter { (id, n) -> id.isNotBlank() && !id.startsWith("seed:") && n > 0 }
            .values.sum()

    private fun totalCaseRecalls(context: Context): Int =
        RecallStore.allRecallCounts(context)
            .filter { (id, n) -> id.startsWith("case_") && n > 0 }
            .values.sum()

    private fun totalMockExams(context: Context): Int =
        StudyProgressStore.examLogs(context).size

    /** 학습일 기준 오늘의 일 번호. 하루 경계(새벽 롤오버)는 학습 달력을 따른다. */
    private fun todayEpochDay(): Long {
        val c = TodayTtsStore.studyCalendar()
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        utc.clear()
        utc.set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
        return utc.timeInMillis / 86_400_000L
    }

    /**
     * 기록은 140일까지만 거슬러 올라가므로, 이어진 구간을 직접 이어 붙여 센다.
     * 돌려주는 값은 지금까지의 최고 연속일.
     */
    private fun trackStreak(context: Context, run: Pair<Int, Int>): Int {
        val p = prefs(context)
        val (len, startOffset) = run
        var best = p.getInt(KEY_BEST_STREAK, 0)
        val edit = p.edit()
        if (len > 0) {
            val end = todayEpochDay() - startOffset
            val begin = end - len + 1
            val savedLen = p.getInt(KEY_RUN_LEN, 0)
            val savedEnd = p.getLong(KEY_RUN_END, Long.MIN_VALUE)
            val joined = savedLen > 0 && savedEnd >= begin - 1 && savedEnd <= end
            val total = if (joined) savedLen + (end - savedEnd).toInt() else len
            val keep = maxOf(total, len)
            edit.putInt(KEY_RUN_LEN, keep).putLong(KEY_RUN_END, end)
            best = maxOf(best, keep)
            edit.putInt(KEY_BEST_STREAK, best)
        }
        edit.apply()
        return best
    }

    fun progress(context: Context, achieveNow: Int, stableNow: Int, run: Pair<Int, Int>): List<Progress> {
        val values = mapOf(
            Group.RECALL to totalRecalls(context),
            Group.ACHIEVE to achieveNow,
            Group.STABLE to stableNow,
            Group.STREAK to trackStreak(context, run),
            Group.CASE to totalCaseRecalls(context),
            Group.MOCK to totalMockExams(context)
        )
        return Group.values().map { g ->
            Progress(g, values.getValue(g), all.filter { it.group == g })
        }
    }

    /** 새로 얻은 트로피를 저장하고 돌려준다. 처음 한 번은 이미 해낸 만큼 조용히 채운다. */
    fun evaluate(context: Context, achieveNow: Int, stableNow: Int, run: Pair<Int, Int>): List<Trophy> {
        val p = prefs(context)
        // 새 묶음(사례·모의고사)이 생긴 뒤 처음 한 번도 이미 해낸 만큼 조용히 채운다.
        val silent = !p.getBoolean(KEY_INIT, false) || !p.getBoolean(KEY_INIT_CASE_MOCK, false)
        val now = System.currentTimeMillis()
        val fresh = mutableListOf<Trophy>()
        val got = mutableListOf<Trophy>()
        progress(context, achieveNow, stableNow, run).forEach { pr ->
            pr.trophies.filter { it.need <= pr.now && !p.contains(PREFIX + it.id) }.forEach { got += it }
        }
        val edit = p.edit()
        got.forEach { t ->
            edit.putLong(PREFIX + t.id, now)
            fresh += t
        }
        edit.putBoolean(KEY_INIT, true).putBoolean(KEY_INIT_CASE_MOCK, true).apply()
        return if (silent) emptyList() else fresh
    }

    fun evaluate(context: Context): List<Trophy> {
        val snap = StudyProgressStore.mastery(context)
        return evaluate(
            context,
            snap.fillPct,
            snap.stable,
            StudyWeekStore.studyStreakRun(context)
        )
    }
}
