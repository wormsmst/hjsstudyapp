package com.example.adminmemo

import android.content.Context

/**
 * 2차 시험까지의 공부 4페이즈.
 * 지금 페이즈는 사용자가 설정에서 고른다. 앱은 넘어갈 때가 됐다고 "제안"만 하고 바꾸지 않는다.
 * 홈의 달성도·안정도·신규는 1·2페이즈면 인출학습(개념), 3·4페이즈면 사례 기준으로 보여 준다.
 */
object PhaseStore {

    const val COUNT = 4

    /** 1→2: 달성도(5번 이상 풀어 본 장의 비율)가 이 값 이상 */
    const val GATE_ACHIEVE = 90

    /** 2→3: 안정도(암기 4칸 이상인 장의 비율)가 이 값 이상 */
    const val GATE_STABLE = 80

    /** 3→4: 사례 안정도(연속 좋음 3번인 사례의 비율)가 이 값 이상 */
    const val GATE_CASE = 80

    /** 2차 시험이 이 일수 안으로 다가오면 4페이즈를 제안한다. */
    const val EXAM_SUGGEST_DAYS = 30

    data class Phase(val no: Int, val name: String, val desc: String)

    val phases = listOf(
        Phase(1, "인출학습 위주", "전 범위를 돌며 인출 횟수를 쌓습니다."),
        Phase(2, "인출학습 굳히기", "잊어 가는 장을 다시 안정권으로 올립니다."),
        Phase(3, "사례인출 + 인출학습", "사례를 쓰며 인출학습도 이어 갑니다."),
        Phase(4, "모의고사 반복", "시험 형식으로 반복합니다.")
    )

    data class Suggestion(val target: Int, val reason: String)

    /** 홈에 보여 줄 수치. 사례 기준이면 isCase. 주간 증감은 인출학습 기준만 있다. */
    data class HomeStats(
        val isCase: Boolean,
        val achievePct: Int,
        val stablePct: Int,
        val fresh: Int,
        val weekAchieve: Int?,
        val weekStable: Int?,
        /** 4페이즈: achievePct 자리에 개념 안정도, stablePct 자리에 사례 안정도를 담는다. */
        val dual: Boolean = false
    )

    data class CaseSnap(val total: Int, val stable: Int) {
        val stablePct: Int get() = if (total == 0) 0 else stable * 100 / total
    }

    // ---- 저장: 폰·태블릿이 같이 쓰도록 phase_state.json에 두고 클라우드와 합친다 ----

    const val FILE = "phase_state.json"
    private const val OLD_PREFS = "phase_store"
    private const val KEY_PHASE = "phase"
    private const val KEY_CASE_FIRST = "case_first_"
    private const val KEY_PERIOD_DAY = "period_day_"
    private const val KEY_EXAM_PERIOD_DAY = "exam_period_day_"
    private const val PERIOD_KEEP_DAYS = 14
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    private class PhaseEntry(var v: Long = 0L, var at: Long = 0L)

    private class PhaseBook(var items: MutableMap<String, PhaseEntry>? = mutableMapOf())

    private val gson = com.google.gson.Gson()
    @Volatile private var cached: PhaseBook? = null

    fun invalidateCache() {
        cached = null
    }

    private fun file(context: Context) = java.io.File(context.applicationContext.filesDir, FILE)

    private fun parseBook(json: String): PhaseBook {
        if (json.isBlank()) return PhaseBook()
        return try {
            val b = gson.fromJson(json, PhaseBook::class.java) ?: PhaseBook()
            b.items = b.items ?: mutableMapOf()
            b
        } catch (_: Exception) {
            PhaseBook()
        }
    }

    /** 예전 SharedPreferences에 있던 값을 한 번 옮긴다. 페이즈는 오래된 값(at=1)으로 넣어, 나중에 고른 값이 이기게 한다. */
    private fun importOldPrefs(context: Context): PhaseBook {
        val book = PhaseBook()
        val p = context.applicationContext.getSharedPreferences(OLD_PREFS, Context.MODE_PRIVATE)
        for ((k, v) in p.all) {
            val n = (v as? Number)?.toLong() ?: continue
            if (k == KEY_PHASE || k.startsWith(KEY_PERIOD_DAY) || k.startsWith(KEY_EXAM_PERIOD_DAY) ||
                k.startsWith(KEY_CASE_FIRST)
            ) {
                book.items!![k] = PhaseEntry(n, 1L)
            }
        }
        return book
    }

    @Synchronized
    private fun book(context: Context): PhaseBook {
        cached?.let { return it }
        val f = file(context)
        val b = if (f.exists()) parseBook(f.readText(Charsets.UTF_8)) else importOldPrefs(context)
        cached = b
        if (!f.exists() && b.items!!.isNotEmpty()) f.writeText(gson.toJson(b), Charsets.UTF_8)
        return b
    }

    private fun getV(context: Context, key: String, def: Long = 0L): Long =
        book(context).items!![key]?.v ?: def

    /** 값을 바꾸고 파일에 쓴 뒤 동기화를 알린다. [prune]에 든 접두어 키 중 [keep]에 없는 오래된 것은 지운다. */
    @Synchronized
    private fun putV(context: Context, key: String, v: Long, prunePrefix: String? = null, keep: Set<String> = emptySet()) {
        val b = book(context)
        val items = b.items!!
        val old = items[key]
        var changed = old == null || old.v != v
        if (changed) items[key] = PhaseEntry(v, System.currentTimeMillis())
        if (prunePrefix != null) {
            val stale = items.keys.filter { it.startsWith(prunePrefix) && it !in keep }
            if (stale.isNotEmpty()) {
                stale.forEach { items.remove(it) }
                changed = true
            }
        }
        if (!changed) return
        file(context).writeText(gson.toJson(b), Charsets.UTF_8)
        FirebaseSyncManager.notifyProgressChanged(context)
    }

    fun isHollowJson(json: String): Boolean = parseBook(json).items!!.isEmpty()

    /**
     * 두 기기의 값을 합친다. 페이즈는 나중에 고른 쪽, 교시 기록은 한쪽이라도 했으면 한 것으로(비트 합),
     * 사례를 처음 푼 시각은 더 이른 쪽을 쓴다.
     */
    fun mergeCloudJson(localJson: String, cloudJson: String): String {
        val a = parseBook(localJson).items!!
        val b = parseBook(cloudJson).items!!
        val out = PhaseBook()
        (a.keys + b.keys).forEach { key ->
            val la = a[key]
            val lb = b[key]
            out.items!![key] = when {
                la == null -> lb!!
                lb == null -> la
                key == KEY_PHASE -> if (lb.at > la.at) lb else la
                key.startsWith(KEY_PERIOD_DAY) || key.startsWith(KEY_EXAM_PERIOD_DAY) ->
                    PhaseEntry(la.v or lb.v, maxOf(la.at, lb.at))
                key.startsWith(KEY_CASE_FIRST) ->
                    PhaseEntry(
                        listOf(la.v, lb.v).filter { it > 0L }.minOrNull() ?: 0L,
                        maxOf(la.at, lb.at)
                    )
                else -> if (lb.at > la.at) lb else la
            }
        }
        return gson.toJson(out)
    }

    fun current(context: Context): Int =
        getV(context, KEY_PHASE, 1L).toInt().coerceIn(1, COUNT)

    fun set(context: Context, phase: Int) {
        putV(context, KEY_PHASE, phase.coerceIn(1, COUNT).toLong())
    }

    fun phase(no: Int): Phase = phases[no.coerceIn(1, COUNT) - 1]

    /** 홈 숫자: 1페이즈는 달성도만, 2·3페이즈는 안정도만(3페이즈는 사례 기준), 4페이즈는 둘 다. */
    fun showAchieve(context: Context): Boolean = current(context).let { it != 2 && it != 3 }

    fun showStable(context: Context): Boolean = current(context) != 1

    fun title(no: Int): String = "${no}페이즈 · ${phase(no).name}"

    /** 채점 항목 중 "있음" 비율이 이 값 이상이면 "잘 떠올림". 2페이즈는 굳히기라 더 높게 요구한다. */
    const val GOOD_PCT = 70
    const val GOOD_PCT_PHASE2 = 85

    fun goodPct(context: Context): Int =
        if (current(context) == 2) GOOD_PCT_PHASE2 else GOOD_PCT

    // ---- 3페이즈: 퀘스트에 끼워 넣는 인출 복습 ----

    /** 복습 기한(일): 암기 칸이 낮을수록 짧다. 1~2칸 7일, 3칸 14일, 4칸 30일, 5칸 45일. */
    fun keepIntervalDays(mem: Int): Int = when {
        mem <= 2 -> 7
        mem == 3 -> 14
        mem == 4 -> 30
        else -> 45
    }

    /**
     * 인출 유지용으로 뽑는 장. 이미 한 번 이상 푼 개념 장 중에서
     * 사무관리론에 35%, 나머지 과목에 65%를 균등하게 나눠 주고 장수는 반올림한다.
     * 과목 안에서는 복습곡선 순서로 고른다: (지난 일수 ÷ 복습 기한)이 큰 장이 먼저,
     * 마지막 채점이 못 풂·반만이었던 장은 한 단계 더 앞선다.
     * 한 과목의 후보가 모자라면 그 몫은 다른 과목의 급한 장이 가져간다.
     * [exclude]에 든 장(오늘 푼 장, 이미 퀘스트인 장)은 뺀다.
     */
    fun pickKeepCards(context: Context, exclude: Set<String>, n: Int): List<Card> {
        if (n <= 0) return emptyList()
        val counts = RecallStore.allRecallCounts(context)
        val lastAt = RecallStore.lastGradeAtMap(context)
        val now = System.currentTimeMillis()
        val day = 24L * 60 * 60 * 1000
        fun urgency(card: Card): Double {
            val last = lastAt[card.id] ?: 0L
            val elapsed = if (last <= 0L) 365.0 else (now - last).toDouble() / day
            val interval = keepIntervalDays(CardStore.getMemoryLevel(context, card.subject, card.topicTitle))
            val weakLast = last > 0L && last <= RecallStore.lastWeakAt(context, card.id)
            return elapsed / interval + if (weakLast) 1.0 else 0.0
        }
        val pool = CardStore.getAllCards(context)
            .filter {
                it.type == "concept" && it.topicTitle.isNotBlank() &&
                    it.id !in exclude && (counts[it.id] ?: 0) >= 1
            }
            .distinctBy { it.topicTitle + "|" + canonicalizeSubject(it.subject) }
            .map { it to urgency(it) }
            .sortedByDescending { it.second }
            .map { it.first }
        val bySubject = linkedMapOf<String, MutableList<Card>>()
        pool.forEach { bySubject.getOrPut(canonicalizeSubject(it.subject)) { mutableListOf() }.add(it) }
        if (bySubject.isEmpty()) return emptyList()
        val subjects = bySubject.keys.sorted()
        val picked = linkedMapOf<String, Card>()
        keepQuotas(subjects, n).forEach { (sub, quota) ->
            bySubject.getValue(sub).take(quota).forEach { picked[it.id] = it }
        }
        for (card in pool) {
            if (picked.size >= n) break
            picked.putIfAbsent(card.id, card)
        }
        return picked.values.toList()
    }

    /** 사무관리론이 인출 유지 퀘스트에서 차지하는 몫(%). 나머지 과목은 균등하게 나눈다. */
    const val KEEP_OFFICE_PCT = 35

    /** 과목별 몫을 반올림으로 정하고, 합이 [n]과 다르면 소수점 이하가 큰(작은) 과목부터 한 장씩 맞춘다. */
    fun keepQuotas(subjects: List<String>, n: Int): Map<String, Int> {
        if (subjects.isEmpty() || n <= 0) return subjects.associateWith { 0 }
        val office = subjects.filter { it.contains("사무관리") }
        val others = subjects - office.toSet()
        val share = LinkedHashMap<String, Double>()
        if (office.isEmpty() || others.isEmpty()) {
            subjects.forEach { share[it] = 1.0 / subjects.size }
        } else {
            office.forEach { share[it] = KEEP_OFFICE_PCT / 100.0 / office.size }
            others.forEach { share[it] = (100 - KEEP_OFFICE_PCT) / 100.0 / others.size }
        }
        val exact = share.mapValues { it.value * n }
        val quota = exact.mapValues { Math.floor(it.value + 0.5).toInt() }.toMutableMap()
        var diff = n - quota.values.sum()
        while (diff != 0) {
            if (diff > 0) {
                val s = quota.keys.maxByOrNull { exact.getValue(it) - quota.getValue(it) } ?: break
                quota[s] = quota.getValue(s) + 1
                diff--
            } else {
                val s = quota.keys.filter { quota.getValue(it) > 0 }
                    .minByOrNull { exact.getValue(it) - quota.getValue(it) } ?: break
                quota[s] = quota.getValue(s) - 1
                diff++
            }
        }
        return quota
    }

    // ---- 2페이즈: 1교시·2교시 번갈아 인출 ----

    private fun dayKeyDaysAgo(days: Int): String {
        val c = TodayTtsStore.studyCalendar()
        c.add(java.util.Calendar.DAY_OF_YEAR, -days)
        return TodayTtsStore.keyOf(c)
    }

    private fun periodMask(context: Context, daysAgo: Int): Int =
        getV(context, KEY_PERIOD_DAY + dayKeyDaysAgo(daysAgo)).toInt()

    /** 인출학습에서 1교시·2교시 범위를 학습한 날을 기록한다. 과목별·사례 인출은 기록하지 않는다. */
    fun noteRecallPeriod(context: Context, period: Int) {
        if (period !in 1..2) return
        val key = KEY_PERIOD_DAY + dayKeyDaysAgo(0)
        val bit = if (period == 1) 1 else 2
        val mask = getV(context, key).toInt()
        if (mask and bit != 0) return
        val keep = (0..PERIOD_KEEP_DAYS).map { KEY_PERIOD_DAY + dayKeyDaysAgo(it) }.toSet()
        putV(context, key, (mask or bit).toLong(), KEY_PERIOD_DAY, keep)
    }

    fun periodDoneToday(context: Context, period: Int): Boolean =
        periodMask(context, 0) and (if (period == 1) 1 else 2) != 0

    /**
     * 2페이즈에서 오늘 추천하는 교시. 가장 최근에 학습한 날의 반대 교시를 권한다.
     * (전날 1교시 → 오늘 2교시, 전날 2교시 → 오늘 1교시, 둘 다 했거나 기록이 없으면 1교시)
     * 2페이즈가 아니면 null.
     */
    fun recommendedPeriod(context: Context): Int? {
        if (current(context) != 2) return null
        for (ago in 1..PERIOD_KEEP_DAYS) {
            val mask = periodMask(context, ago)
            if (mask == 0) continue
            return if (mask == 1) 2 else 1
        }
        return 1
    }

    // ---- 4페이즈: 오늘 볼 모의고사 교시 ----

    private fun examMask(context: Context, daysAgo: Int): Int =
        getV(context, KEY_EXAM_PERIOD_DAY + dayKeyDaysAgo(daysAgo)).toInt()

    /** 모의고사를 본 과목이 몇 교시에 속하는지. 모르면 null. */
    fun examPeriodOf(context: Context, subject: String): Int? {
        val sub = canonicalizeSubject(subject)
        return when {
            sub in StudyProgressStore.periodSubjects(context, 1) -> 1
            sub in StudyProgressStore.periodSubjects(context, 2) -> 2
            else -> null
        }
    }

    fun noteExamPeriod(context: Context, subject: String) {
        val period = examPeriodOf(context, subject) ?: return
        val key = KEY_EXAM_PERIOD_DAY + dayKeyDaysAgo(0)
        val bit = if (period == 1) 1 else 2
        val mask = getV(context, key).toInt()
        if (mask and bit != 0) return
        val keep = (0..PERIOD_KEEP_DAYS).map { KEY_EXAM_PERIOD_DAY + dayKeyDaysAgo(it) }.toSet()
        putV(context, key, (mask or bit).toLong(), KEY_EXAM_PERIOD_DAY, keep)
    }

    fun examPeriodsDoneToday(context: Context): Set<Int> {
        val mask = examMask(context, 0)
        return buildSet {
            if (mask and 1 != 0) add(1)
            if (mask and 2 != 0) add(2)
        }
    }

    /**
     * 4페이즈에서 오늘 볼 모의고사 교시. 공부시간(2시간 단위, 버림)이 1교시분이면 전날과 번갈아 한 교시만,
     * 2교시분 이상이면 1·2교시 모두. 이미 본 교시는 뺀다. 4페이즈가 아니면 빈 목록.
     */
    fun examPeriodsToday(context: Context): List<Int> {
        if (current(context) != 4) return emptyList()
        val n = StudyLoadStore.examPeriodsFor(context, StudyLoadStore.dowAt())
        if (n <= 0) return emptyList()
        val done = examPeriodsDoneToday(context)
        val plan = if (n >= 2) listOf(1, 2) else {
            // 오늘 이미 한 교시를 봤으면 그것이 오늘의 한 교시다.
            if (done.isNotEmpty()) listOf(done.first()) else {
                var reco = 1
                for (ago in 1..PERIOD_KEEP_DAYS) {
                    val mask = examMask(context, ago)
                    if (mask == 0) continue
                    reco = if (mask == 1) 2 else 1
                    break
                }
                listOf(reco)
            }
        }
        return plan.filter { it !in done }
    }

    /** 3·4페이즈는 사례 기준으로 본다. */
    fun usesCaseStats(context: Context): Boolean = current(context) >= 3

    /** 사례를 처음 인출했을 때 기록한다. (신규 = 최근 7일 처음 인출한 사례) */
    fun noteCaseFirstRecall(context: Context, cardId: String) {
        if (!cardId.startsWith("case_")) return
        val key = KEY_CASE_FIRST + cardId
        if (book(context).items!!.containsKey(key)) return
        putV(context, key, System.currentTimeMillis())
    }

    private fun caseCards(context: Context): List<Card> =
        MockExamStore.getAll(context)
            .filter { it.question.isNotBlank() && it.explanation.isNotBlank() }
            .map { MockExamRepository.toRecallCard(it) }

    fun caseSnap(context: Context): CaseSnap {
        val cards = caseCards(context)
        val stableIds = RecallStore.caseStableIds(context)
        return CaseSnap(cards.size, cards.count { it.id in stableIds })
    }

    /** 사례 문항마다 이어진 "잘 떠올림" 횟수(안정 판단용). 안 푼 사례는 0. */
    fun caseStreaks(context: Context): List<Int> {
        val streaks = RecallStore.goodStreaks(context)
        return caseCards(context).map { streaks[it.id] ?: 0 }
    }

    /** 최근 7일 처음 인출한 사례 수. */
    fun caseFresh7(context: Context): Int {
        val since = System.currentTimeMillis() - WEEK_MS
        val ids = caseCards(context).map { it.id }.toSet()
        return book(context).items!!.count { (k, e) ->
            k.startsWith(KEY_CASE_FIRST) && e.v >= since && k.removePrefix(KEY_CASE_FIRST) in ids
        }
    }

    fun homeStats(context: Context): HomeStats {
        if (usesCaseStats(context)) {
            val c = caseSnap(context)
            val week = SkillPulseStore.weekPctDelta(context)
            if (current(context) >= 4) {
                // 4페이즈: 개념 안정도와 사례 안정도를 나란히 보여 준다.
                val concept = StudyProgressStore.mastery(context)
                return HomeStats(
                    true, concept.stablePct, c.stablePct, caseFresh7(context),
                    week.stable, week.caseStable, dual = true
                )
            }
            // 3페이즈는 달성도 칸을 숨기므로 첫 값은 쓰이지 않는다.
            return HomeStats(true, 0, c.stablePct, caseFresh7(context), null, week.caseStable)
        }
        val snap = StudyProgressStore.mastery(context)
        val week = SkillPulseStore.weekPctDelta(context)
        return HomeStats(
            false, snap.fillPct, snap.stablePct,
            StudyWeekStore.last7NewCount(context), week.achieve, week.stable
        )
    }

    /** 2차 시험까지 남은 날. 시험일이 없거나 지났으면 null. */
    private fun examDaysLeft(context: Context): Int? {
        val d2 = AppPrefs.getExam2DateMillis(context)
        if (!DdayCalculator.isUpcoming(d2)) return null
        return DdayCalculator.daysUntil(d2)
    }

    /** 다음 페이즈로 넘어갈 때가 됐으면 제안, 아니면 null. 현재 페이즈는 바꾸지 않는다. */
    fun suggestion(context: Context): Suggestion? {
        val cur = current(context)
        if (cur >= COUNT) return null
        return when (cur) {
            1 -> {
                val pct = StudyProgressStore.mastery(context).fillPct
                if (pct >= GATE_ACHIEVE) Suggestion(2, "달성도 ${pct}%에 도달했습니다") else null
            }
            2 -> {
                val pct = StudyProgressStore.mastery(context).stablePct
                if (pct >= GATE_STABLE) Suggestion(3, "안정도 ${pct}%에 도달했습니다") else null
            }
            else -> {
                val left = examDaysLeft(context)
                val pct = caseSnap(context).stablePct
                when {
                    left != null && left <= EXAM_SUGGEST_DAYS ->
                        Suggestion(4, "2차 시험이 ${left}일 남았습니다")
                    pct >= GATE_CASE ->
                        Suggestion(4, "사례 안정도 ${pct}%에 도달했습니다")
                    else -> null
                }
            }
        }
    }

    /** 다음 페이즈까지 얼마나 남았는지 한 줄. 마지막 페이즈면 null. */
    fun gateLine(context: Context): String? {
        val cur = current(context)
        if (cur >= COUNT) return null
        return when (cur) {
            1 -> "${cur + 1}페이즈까지  달성도 ${StudyProgressStore.mastery(context).fillPct}% / $GATE_ACHIEVE%"
            2 -> "${cur + 1}페이즈까지  안정도 ${StudyProgressStore.mastery(context).stablePct}% / $GATE_STABLE%"
            else -> {
                val left = examDaysLeft(context)
                val base = "${cur + 1}페이즈까지  사례 안정도 ${caseSnap(context).stablePct}% / $GATE_CASE%  (연속 ${RecallStore.CASE_STABLE_STREAK}번 잘 떠올림)"
                if (left != null && left > EXAM_SUGGEST_DAYS) {
                    "$base  ·  시험 ${EXAM_SUGGEST_DAYS}일 전이면 제안"
                } else base
            }
        }
    }
}
