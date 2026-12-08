package com.example.adminmemo

import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.util.Calendar

private data class StudyLoadBook(
    var cardsPerHalf: Int = 3,
    var cardsPerHalf2: Int? = null,
    var caseRatio: Int? = null,
    var examCaseShare: Int? = null,
    var casePerHour: Int? = null,
    var questPerHalf: Int? = null,
    var minutes: MutableMap<String, Int> = mutableMapOf(),
    var lastMinutes: MutableMap<String, Int> = mutableMapOf(),
    var complyPct: Int = 100,
    var newPerDay: Int? = null,
    var todayOverrideDate: String = "",
    var todayOverrideCards: Int? = null,
    var updatedAt: Long = 0L
)

data class LoadForecast(
    val topics: Int,
    val need: Int,
    val gatePct: Int,
    val stable: Boolean,
    val target: Int,
    val weekPlan: Int,
    val weekEffective: Int,
    val remaining: Int,
    val days: Int?,
    val doneAt: Long?,
    val alreadyDone: Boolean
)

/** 요일별 공부시간(30분 단위)과 30분당 인출 장수. */
object StudyLoadStore {
    private const val PREFS = "study_load"
    private const val FILE = "study_load.json"
    private const val KEY_CARDS_PER_HALF = "cards_per_half"
    const val STEP_MIN = 30
    const val MAX_MIN = 12 * 60
    const val TODAY_OVERRIDE_MAX = 60
    private const val DEFAULT_CARDS = 3
    private const val DEFAULT_WEEKDAY_MIN = 120
    private const val DEFAULT_WEEKEND_MIN = 180
    private const val DEFAULT_NEW_PER_DAY = 3
    private const val FORECAST_MAX_DAYS = 3650
    val COMPLY_PCTS = listOf(50, 55, 60, 65, 70, 75, 80, 85, 90, 95, 100)
    val NEW_PER_DAYS = (0..10).toList()
    private const val DEFAULT_CASE_RATIO = 70
    const val CASE_RATIO_STEP = 5
    private const val DEFAULT_CASE_PER_HOUR = 3
    private const val DEFAULT_QUEST_PER_HALF = 8
    const val QUEST_PER_HALF_MIN = 4
    const val QUEST_PER_HALF_MAX = 10
    val CASE_PER_HOURS = listOf(2, 3, 4, 5)
    private val gson = Gson()

    val weekDays = listOf(
        Calendar.MONDAY to "월요일",
        Calendar.TUESDAY to "화요일",
        Calendar.WEDNESDAY to "수요일",
        Calendar.THURSDAY to "목요일",
        Calendar.FRIDAY to "금요일",
        Calendar.SATURDAY to "토요일",
        Calendar.SUNDAY to "일요일"
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun file(context: Context) = File(context.filesDir, FILE)

    private fun parse(json: String): StudyLoadBook {
        if (json.isBlank()) return StudyLoadBook()
        return try {
            val book = gson.fromJson(json, StudyLoadBook::class.java) ?: StudyLoadBook()
            book.minutes = book.minutes ?: mutableMapOf()
            book.lastMinutes = book.lastMinutes ?: mutableMapOf()
            book.complyPct = COMPLY_PCTS.find { it == book.complyPct } ?: 100
            book
        } catch (_: Exception) {
            StudyLoadBook()
        }
    }

    private fun read(context: Context): StudyLoadBook {
        val f = file(context)
        if (f.exists()) return parse(f.readText(Charsets.UTF_8))
        return migratePrefs(context)
    }

    private fun migratePrefs(context: Context): StudyLoadBook {
        val p = prefs(context)
        val book = StudyLoadBook(
            cardsPerHalf = p.getInt(KEY_CARDS_PER_HALF, DEFAULT_CARDS).coerceIn(1, 20),
            updatedAt = 0L
        )
        weekDays.forEach { (dow, _) ->
            if (p.contains(minKey(dow))) {
                book.minutes[dow.toString()] = p.getInt(minKey(dow), defaultMinutes(dow))
            }
            if (p.contains(lastKey(dow))) {
                book.lastMinutes[dow.toString()] = p.getInt(lastKey(dow), defaultMinutes(dow))
            }
        }
        return book
    }

    private fun write(context: Context, book: StudyLoadBook, notify: Boolean = true) {
        if (notify) book.updatedAt = System.currentTimeMillis()
        file(context).writeText(gson.toJson(book), Charsets.UTF_8)
        if (notify) {
            AppPrefs.setLocalSyncTimestamp(context, book.updatedAt)
            FirebaseSyncManager.notifyProgressChanged(context)
        }
    }

    /** 지금 페이즈의 30분당 인출 장수. 3·4페이즈의 개념 인출은 2페이즈 속도를 따른다. */
    fun cardsPerHalfHour(context: Context): Int = cardsPerHalfFor(context, PhaseStore.current(context))

    /** 1페이즈와 2페이즈는 속도를 따로 둔다. 2페이즈를 정하지 않았으면 1페이즈 값을 쓴다. */
    fun cardsPerHalfFor(context: Context, phase: Int): Int {
        val book = read(context)
        val v = if (phase <= 1) book.cardsPerHalf else (book.cardsPerHalf2 ?: book.cardsPerHalf)
        return v.coerceIn(1, 20)
    }

    fun setCardsPerHalfFor(context: Context, phase: Int, n: Int) {
        val book = read(context)
        val v = n.coerceIn(1, 20)
        if (phase <= 1) book.cardsPerHalf = v else book.cardsPerHalf2 = v
        write(context, book)
    }

    fun setCardsPerHalfHour(context: Context, n: Int) =
        setCardsPerHalfFor(context, PhaseStore.current(context), n)

    // ---- 3페이즈: 사례 학습시간 / 사례 시간당 문제 수 / 퀘스트 인출 30분당 문제 수 ----

    /** 사례 학습 비율(%, 5% 단위). 그날 공부시간 중 이 비율을 사례에 쓰고 나머지가 퀘스트 인출 시간이다. */
    fun caseRatio(context: Context): Int =
        ((read(context).caseRatio ?: DEFAULT_CASE_RATIO) / CASE_RATIO_STEP * CASE_RATIO_STEP).coerceIn(0, 100)

    fun setCaseRatio(context: Context, pct: Int) {
        val book = read(context)
        book.caseRatio = (pct / CASE_RATIO_STEP * CASE_RATIO_STEP).coerceIn(0, 100)
        write(context, book)
    }

    fun stepCaseRatio(context: Context, dir: Int) =
        setCaseRatio(context, caseRatio(context) + dir * CASE_RATIO_STEP)

    fun casePerHour(context: Context): Int =
        CASE_PER_HOURS.find { it == read(context).casePerHour } ?: DEFAULT_CASE_PER_HOUR

    fun stepCasePerHour(context: Context, dir: Int) {
        val i = CASE_PER_HOURS.indexOf(casePerHour(context)) + dir
        if (i !in CASE_PER_HOURS.indices) return
        val book = read(context)
        book.casePerHour = CASE_PER_HOURS[i]
        write(context, book)
    }

    fun questPerHalf(context: Context): Int =
        (read(context).questPerHalf ?: DEFAULT_QUEST_PER_HALF).coerceIn(QUEST_PER_HALF_MIN, QUEST_PER_HALF_MAX)

    fun setQuestPerHalf(context: Context, n: Int) {
        val book = read(context)
        book.questPerHalf = n.coerceIn(QUEST_PER_HALF_MIN, QUEST_PER_HALF_MAX)
        write(context, book)
    }

    // ---- 4페이즈: 모의고사는 2시간 단위(버림)로 교시를 정하고, 남는 시간이 퀘스트 인출 시간이다 ----

    const val EXAM_BLOCK_MIN = 120

    /** 그 요일 모의고사 교시 수: 공부시간 ÷ 2시간(버림), 최대 2. */
    fun examPeriodsFor(context: Context, dow: Int): Int =
        (minutesFor(context, dow) / EXAM_BLOCK_MIN).coerceIn(0, 2)

    /** 모의고사에 쓰고 남는 시간(분) = 퀘스트 인출 시간. */
    fun examLeftoverMinutes(context: Context, dow: Int): Int =
        (minutesFor(context, dow) - examPeriodsFor(context, dow) * EXAM_BLOCK_MIN).coerceAtLeast(0)

    /** 퀘스트 인출 총 장수(사례 복습이 차지하는 몫까지 포함한 시간 환산 장수). */
    fun examQuestCardsFor(context: Context, dow: Int): Int =
        (examLeftoverMinutes(context, dow) * questPerHalf(context) + STEP_MIN / 2) / STEP_MIN

    val EXAM_CASE_SHARES = listOf(0, 10, 20, 30, 40, 50)
    private const val DEFAULT_EXAM_CASE_SHARE = 50

    /** 4페이즈 퀘스트 시간 중 사례 복습에 쓰는 최대 비율(%). */
    fun examCaseShare(context: Context): Int =
        EXAM_CASE_SHARES.find { it == read(context).examCaseShare } ?: DEFAULT_EXAM_CASE_SHARE

    fun stepExamCaseShare(context: Context, dir: Int) {
        val i = EXAM_CASE_SHARES.indexOf(examCaseShare(context)) + dir
        if (i !in EXAM_CASE_SHARES.indices) return
        val book = read(context)
        book.examCaseShare = EXAM_CASE_SHARES[i]
        write(context, book)
    }

    /** 그 요일 사례 복습 퀘스트 상한(문제 수). 남는 시간 × 사례 비율을 시간당 문제 수로 환산해 반올림. */
    fun examCaseCapFor(context: Context, dow: Int): Int =
        (examLeftoverMinutes(context, dow) * examCaseShare(context) * casePerHour(context) + 3000) / 6000

    fun todayExamCaseCap(context: Context, now: Long = System.currentTimeMillis()): Int =
        if (PhaseStore.current(context) != 4) 0 else examCaseCapFor(context, dowAt(now))

    /** 사례 한 문제가 차지하는 퀘스트 인출 장수(시간 환산). 시간당 4문제·30분당 8장이면 4장. */
    fun caseEquivCards(context: Context): Int =
        ((2 * questPerHalf(context) + casePerHour(context) / 2) / casePerHour(context)).coerceAtLeast(1)

    /** 그 요일에 사례에 쓰는 시간(분) = 공부시간 × 사례 비율. */
    fun caseMinutesFor(context: Context, dow: Int): Int =
        minutesFor(context, dow) * caseRatio(context) / 100

    /** 그 요일 퀘스트 인출 시간(분) = 공부시간 − 사례 시간. */
    fun questMinutesFor(context: Context, dow: Int): Int =
        (minutesFor(context, dow) - caseMinutesFor(context, dow)).coerceAtLeast(0)

    /** 사례 문제 수. 시간당 문제 수로 환산하고 반올림한다. (1시간 4문제 × 90분 = 6문제, 시간당 3문제 × 90분 = 4.5 → 5문제) */
    fun caseCountFor(context: Context, dow: Int): Int =
        (minutesFor(context, dow) * caseRatio(context) * casePerHour(context) + 3000) / 6000

    /** 퀘스트 인출 장수. 30분당 장수로 환산하고 반올림한다. */
    fun questCardsFor(context: Context, dow: Int): Int {
        val total = minutesFor(context, dow)
        if (total <= 0) return 0
        val questMin100 = total * (100 - caseRatio(context))
        return (questMin100 * questPerHalf(context) + 1500) / 3000
    }

    /** 오늘 풀 사례 문제 수. 3페이즈가 아니면 0(기존 고정 분량을 쓴다). */
    fun todayCaseCount(context: Context, now: Long = System.currentTimeMillis()): Int {
        if (PhaseStore.current(context) != 3) return 0
        return caseCountFor(context, dowAt(now))
    }

    private fun defaultMinutes(dow: Int): Int =
        if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) DEFAULT_WEEKEND_MIN
        else DEFAULT_WEEKDAY_MIN

    fun minutesFor(context: Context, dow: Int): Int {
        val raw = read(context).minutes[dow.toString()] ?: defaultMinutes(dow)
        return (raw / STEP_MIN * STEP_MIN).coerceIn(0, MAX_MIN)
    }

    fun setMinutes(context: Context, dow: Int, minutes: Int) {
        val v = (minutes / STEP_MIN * STEP_MIN).coerceIn(0, MAX_MIN)
        val book = read(context)
        book.minutes[dow.toString()] = v
        if (v > 0) book.lastMinutes[dow.toString()] = v
        write(context, book)
    }

    fun isRest(context: Context, dow: Int): Boolean = minutesFor(context, dow) <= 0

    fun setRest(context: Context, dow: Int, rest: Boolean) {
        if (rest) {
            val book = read(context)
            book.minutes[dow.toString()] = 0
            write(context, book)
        } else {
            val last = read(context).lastMinutes[dow.toString()] ?: defaultMinutes(dow)
            setMinutes(context, dow, last.coerceAtLeast(STEP_MIN))
        }
    }

    fun dowAt(now: Long = System.currentTimeMillis()): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = now
        if (cal.get(Calendar.HOUR_OF_DAY) < TodayTtsStore.STUDY_DAY_ROLL_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return cal.get(Calendar.DAY_OF_WEEK)
    }

    fun todayMinutes(context: Context, now: Long = System.currentTimeMillis()): Int =
        minutesFor(context, dowAt(now))

    fun plannedTodayCards(context: Context, now: Long = System.currentTimeMillis()): Int =
        plannedCardsFor(context, dowAt(now))

    fun todayOverrideMax(context: Context): Int {
        val plan = plannedTodayCards(context)
        return maxOf(plan * 2, cardsPerHalfHour(context) * 8, 20).coerceAtMost(TODAY_OVERRIDE_MAX)
    }

    fun hasTodayOverride(context: Context): Boolean {
        val book = read(context)
        return book.todayOverrideDate == TodayTtsStore.todayKey() && book.todayOverrideCards != null
    }

    fun todayCards(context: Context, now: Long = System.currentTimeMillis()): Int {
        val book = read(context)
        val over = book.todayOverrideCards
        if (book.todayOverrideDate == TodayTtsStore.todayKey() && over != null) {
            return over.coerceIn(0, todayOverrideMax(context))
        }
        return plannedTodayCards(context, now)
    }

    fun setTodayOverrideCards(context: Context, n: Int) {
        val plan = plannedTodayCards(context)
        val v = n.coerceIn(0, todayOverrideMax(context))
        if (v == plan) {
            clearTodayOverride(context)
            return
        }
        val book = read(context)
        book.todayOverrideDate = TodayTtsStore.todayKey()
        book.todayOverrideCards = v
        write(context, book)
    }

    fun clearTodayOverride(context: Context) {
        val book = read(context)
        if (book.todayOverrideDate.isBlank() && book.todayOverrideCards == null) return
        book.todayOverrideDate = ""
        book.todayOverrideCards = null
        write(context, book)
    }

    fun weekdayLabel(dow: Int): String =
        weekDays.firstOrNull { it.first == dow }?.second ?: ""

    /** 15분 단위 보충. 30분당 인출을 올림으로 환산한다. */
    fun extraCardCount(context: Context, minutes: Int): Int {
        val n = cardsPerHalfHour(context)
        val m = minutes.coerceIn(15, 45)
        return ((n * m + 29) / 30).coerceAtLeast(1)
    }

    fun formatMinutes(minutes: Int): String {
        if (minutes <= 0) return "휴식"
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}시간 ${m}분"
            h > 0 -> "${h}시간"
            else -> "${m}분"
        }
    }

    fun complyPct(context: Context): Int = read(context).complyPct

    fun setComplyPct(context: Context, pct: Int) {
        val book = read(context)
        book.complyPct = COMPLY_PCTS.find { it == pct } ?: 100
        write(context, book)
    }

    fun stepComplyPct(context: Context, dir: Int) {
        val i = (COMPLY_PCTS.indexOf(complyPct(context)).takeIf { it >= 0 } ?: COMPLY_PCTS.lastIndex) + dir
        if (i in COMPLY_PCTS.indices) setComplyPct(context, COMPLY_PCTS[i])
    }

    fun newPerDay(context: Context): Int =
        (read(context).newPerDay ?: DEFAULT_NEW_PER_DAY).coerceIn(NEW_PER_DAYS.first(), NEW_PER_DAYS.last())

    fun setNewPerDay(context: Context, n: Int) {
        val book = read(context)
        book.newPerDay = n.coerceIn(NEW_PER_DAYS.first(), NEW_PER_DAYS.last())
        write(context, book)
    }

    fun stepNewPerDay(context: Context, dir: Int) {
        val i = (NEW_PER_DAYS.indexOf(newPerDay(context)).takeIf { it >= 0 } ?: NEW_PER_DAYS.indexOf(DEFAULT_NEW_PER_DAY)) + dir
        if (i in NEW_PER_DAYS.indices) setNewPerDay(context, NEW_PER_DAYS[i])
    }

    /** 그 요일의 인출 장수. 3페이즈는 퀘스트 인출 시간 기준, 그 외는 공부시간 기준. */
    fun plannedCardsFor(context: Context, dow: Int, phase: Int = PhaseStore.current(context)): Int {
        val min = minutesFor(context, dow)
        if (min <= 0) return 0
        if (phase == 3) return questCardsFor(context, dow)
        if (phase == 4) return examQuestCardsFor(context, dow)
        return (min / STEP_MIN) * cardsPerHalfFor(context, phase)
    }

    fun weekCaseCount(context: Context): Int =
        weekDays.sumOf { caseCountFor(context, it.first) }

    fun effectiveCardsFor(context: Context, dow: Int, phase: Int = PhaseStore.current(context)): Int {
        val plan = plannedCardsFor(context, dow, phase)
        if (plan <= 0) return 0
        return ((plan * complyPct(context) + 50) / 100).coerceIn(1, plan)
    }

    fun weekPlannedCards(context: Context, phase: Int = PhaseStore.current(context)): Int =
        weekDays.sumOf { plannedCardsFor(context, it.first, phase) }

    fun weekEffectiveCards(context: Context, phase: Int = PhaseStore.current(context)): Int =
        weekDays.sumOf { effectiveCardsFor(context, it.first, phase) }

    /** 개념 주제별 (인출 횟수, 암기 칸). 같은 과목·주제는 한 주제로 센다. */
    private fun topicStates(context: Context): List<Pair<Int, Int>> {
        val byTopic = linkedMapOf<String, Pair<Int, Int>>()
        for (card in CardStore.getAllCards(context)) {
            if (card.type != "concept") continue
            if (card.topicTitle.isBlank() || card.back.isBlank()) continue
            val key = canonicalizeSubject(card.subject) + "\u0000" + card.topicTitle.trim()
            val n = RecallStore.recallCount(context, card.id).coerceAtLeast(0)
            val mem = CardStore.getMemoryLevel(context, card.subject, card.topicTitle)
            val old = byTopic[key]
            byTopic[key] = if (old == null) n to mem else maxOf(old.first, n) to maxOf(old.second, mem)
        }
        return byTopic.values.toList()
    }

    /** 암기 4칸(안정권)까지 올리는 데 필요한 "잘 떠올림" 횟수. 1→2 두 번, 2→3 두 번, 3→4 세 번 연속. */
    private fun goodsToStable(n: Int, mem: Int): Int {
        if (n <= 0) return 7
        return when {
            mem >= 4 -> 0
            mem == 3 -> 3
            mem == 2 -> 5
            else -> 7
        }
    }

    private fun studyDayStart(): Calendar {
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) < TodayTtsStore.STUDY_DAY_ROLL_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal
    }

    /**
     * 1페이즈는 달성도(주제의 90%가 5회 이상), 2페이즈는 안정도(주제의 80%가 암기 4칸 이상)까지의 예상.
     * 1페이즈는 하루 신규 개수를 지키며 신규를 열고, 남는 칸은 5회에 가까운 주제부터 채운다.
     * 2페이즈는 모두 "잘 떠올림"이라 보고 비용이 적은 주제부터 안정권으로 올린다.
     */
    fun forecast(context: Context, phase: Int = PhaseStore.current(context)): LoadForecast {
        val stable = phase >= 2
        val states = topicStates(context)
        val topics = states.size
        val gate = if (stable) PhaseStore.GATE_STABLE else PhaseStore.GATE_ACHIEVE
        val target = StudyProgressStore.ACHIEVE_RECALLS
        val need = (topics * gate + 99) / 100
        val weekPlan = weekPlannedCards(context, phase)
        val weekEff = weekEffectiveCards(context, phase)
        fun result(remaining: Int, days: Int?, doneAt: Long?, done: Boolean) =
            LoadForecast(topics, need, gate, stable, target, weekPlan, weekEff, remaining, days, doneAt, done)
        if (topics == 0) return result(0, 0, System.currentTimeMillis(), true)

        return if (stable) stableForecast(context, phase, states, need, ::result)
        else reachForecast(context, phase, states, need, target, ::result)
    }

    private fun reachForecast(
        context: Context,
        phase: Int,
        states: List<Pair<Int, Int>>,
        need: Int,
        target: Int,
        result: (Int, Int?, Long?, Boolean) -> LoadForecast
    ): LoadForecast {
        val counts = states.map { it.first }.toIntArray()
        val remaining = counts.sortedDescending().take(need).sumOf { (target - it).coerceAtLeast(0) }
        if (remaining <= 0) return result(0, 0, System.currentTimeMillis(), true)
        if (weekEffectiveCards(context, phase) <= 0) return result(remaining, null, null, false)
        val cal = studyDayStart()
        val dailyNew = newPerDay(context)
        var days = 0
        while (days < FORECAST_MAX_DAYS) {
            days++
            var slots = effectiveCardsFor(context, cal.get(Calendar.DAY_OF_WEEK), phase)
            val used = mutableSetOf<Int>()
            var fresh = 0
            if (slots > 0) {
                for (i in counts.indices) {
                    if (fresh >= dailyNew || slots <= 0) break
                    if (counts[i] != 0) continue
                    counts[i] = 1
                    used.add(i)
                    fresh++
                    slots--
                }
                while (slots > 0) {
                    var best = -1
                    var bestCnt = -1
                    for (i in counts.indices) {
                        if (i in used) continue
                        val n = counts[i]
                        if (n in 1 until target && n > bestCnt) {
                            best = i
                            bestCnt = n
                        }
                    }
                    if (best < 0) break
                    counts[best]++
                    used.add(best)
                    slots--
                }
            }
            if (counts.count { it >= target } >= need) {
                return result(remaining, days, cal.timeInMillis, false)
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return result(remaining, null, null, false)
    }

    private fun stableForecast(
        context: Context,
        phase: Int,
        states: List<Pair<Int, Int>>,
        need: Int,
        result: (Int, Int?, Long?, Boolean) -> LoadForecast
    ): LoadForecast {
        val costs = states.map { goodsToStable(it.first, it.second) }
        val already = costs.count { it == 0 }
        val lack = need - already
        if (lack <= 0) return result(0, 0, System.currentTimeMillis(), true)
        var remaining = costs.filter { it > 0 }.sorted().take(lack).sum()
        val total = remaining
        if (weekEffectiveCards(context, phase) <= 0) return result(total, null, null, false)
        val cal = studyDayStart()
        var days = 0
        while (days < FORECAST_MAX_DAYS) {
            days++
            remaining -= effectiveCardsFor(context, cal.get(Calendar.DAY_OF_WEEK), phase)
            if (remaining <= 0) return result(total, days, cal.timeInMillis, false)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return result(total, null, null, false)
    }

    /**
     * 사례 안정도(연속 좋음 3번인 문항이 GATE_CASE% 이상)까지 남은 사례 인출 횟수와 걸리는 날.
     * 요일별 사례 문제 수(이행률 반영)로 센다.
     */
    data class CaseForecast(
        val total: Int,
        val needCases: Int,
        val remaining: Int,
        val weekCases: Int,
        val days: Int?,
        val doneAt: Long?,
        val alreadyDone: Boolean
    )

    fun caseForecast(context: Context): CaseForecast {
        // 사례 안정 = 연속 "잘 떠올림" 3번. 모두 잘 떠올린다고 보고, 필요 횟수가 적은 사례부터 채운다.
        val costs = PhaseStore.caseStreaks(context)
            .map { (RecallStore.CASE_STABLE_STREAK - it).coerceAtLeast(0) }
        val total = costs.size
        val need = (total * PhaseStore.GATE_CASE + 99) / 100
        val lack = need - costs.count { it == 0 }
        val remaining = if (lack <= 0) 0 else costs.filter { it > 0 }.sorted().take(lack).sum()
        val weekCases = weekCaseCount(context)
        if (total == 0 || remaining <= 0) {
            return CaseForecast(total, need, 0, weekCases, 0, System.currentTimeMillis(), true)
        }
        if (weekCases <= 0) return CaseForecast(total, need, remaining, 0, null, null, false)
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) < TodayTtsStore.STUDY_DAY_ROLL_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val comply = complyPct(context)
        var left = remaining
        var days = 0
        while (days < FORECAST_MAX_DAYS) {
            days++
            val plan = caseCountFor(context, cal.get(Calendar.DAY_OF_WEEK))
            if (plan > 0) left -= ((plan * comply + 50) / 100).coerceIn(1, plan)
            if (left <= 0) return CaseForecast(total, need, remaining, weekCases, days, cal.timeInMillis, false)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return CaseForecast(total, need, remaining, weekCases, null, null, false)
    }

    /** 지금 분량(신규 인출·요일 슬롯)으로 미인출 장이 0이 되기까지 걸리는 날. 계산 불가면 null. */
    fun daysToOpenUnseen(context: Context, unseen: Int): Int? {
        if (unseen <= 0) return 0
        val dailyNew = newPerDay(context)
        if (dailyNew <= 0 || weekEffectiveCards(context) <= 0) return null
        val cal = Calendar.getInstance()
        if (cal.get(Calendar.HOUR_OF_DAY) < TodayTtsStore.STUDY_DAY_ROLL_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        var left = unseen
        var days = 0
        while (days < FORECAST_MAX_DAYS && left > 0) {
            days++
            val slots = effectiveCardsFor(context, cal.get(Calendar.DAY_OF_WEEK))
            if (slots > 0) left -= minOf(dailyNew, slots, left)
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return if (left > 0) null else days
    }

    fun mergeCloudJson(localJson: String, cloudJson: String): String {
        val a = parse(localJson)
        val b = parse(cloudJson)
        fun placeholder(book: StudyLoadBook): Boolean =
            book.minutes.isEmpty() && book.lastMinutes.isEmpty() && book.cardsPerHalf == DEFAULT_CARDS
        val newer = when {
            placeholder(a) && !placeholder(b) -> b
            placeholder(b) && !placeholder(a) -> a
            a.updatedAt <= 0L && b.updatedAt <= 0L -> if (!placeholder(b)) b else a
            a.updatedAt <= 0L -> b
            b.updatedAt <= 0L -> a
            a.updatedAt >= b.updatedAt -> a
            else -> b
        }
        return gson.toJson(newer)
    }

    private fun minKey(dow: Int) = "min_$dow"
    private fun lastKey(dow: Int) = "last_min_$dow"
}
