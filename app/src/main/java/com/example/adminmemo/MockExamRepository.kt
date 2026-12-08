package com.example.adminmemo

import android.content.Context
import com.google.gson.Gson
import java.io.File

data class MockExamItem(
    val id: String,
    val subject: String,
    val title: String,
    val question: String,
    val explanation: String,
    val keywords: List<String> = emptyList(),
    val issues: List<String> = emptyList(),
    val topic: String = "",
    val themes: List<String>? = emptyList()
) {
    fun keywordList(): List<String> =
        (if (keywords.isNotEmpty()) keywords else issues).distinct()

    /** 해답에만 적는 테마. 문제 화면에는 쓰지 않는다. */
    fun themeList(): List<String> =
        themes.orEmpty().map { it.trim() }.filter { it.isNotBlank() }.distinct()

    fun answerWithThemes(): String {
        val names = themeList()
        val body = explanation.trim()
        if (names.isEmpty()) return body
        return "테마  ${names.joinToString(" · ")}\n\n$body"
    }
}

private class MockExamBook(
    var subjects: MutableMap<String, MockExamSubjectState>? = mutableMapOf(),
    var updatedAt: Long = 0L
)

private class MockExamSubjectState(
    var used: MutableList<String>? = mutableListOf(),
    var cycle: Int = 0,
    var retryId: String? = "",
    var retryAt: Long = 0L,
    var retryClearedAt: Long = 0L,
    var sessions: MutableList<MockExamShortSession>? = mutableListOf()
)

private class MockExamShortSession(
    var topics: MutableList<String>? = mutableListOf(),
    var at: Long = 0L
)

object MockExamRepository {
    const val FILE = "mock_exam_used.json"
    private const val PREFS = "mock_exam_used"
    private val gson = Gson()
    @Volatile private var cached: MockExamBook? = null

    fun invalidateCache() {
        cached = null
    }

    fun loadMockExams(context: Context): List<MockExamItem> = MockExamStore.getAll(context)

    fun toRecallCard(item: MockExamItem): Card = Card(
        id = "case_${item.id}",
        type = "concept",
        subject = item.subject,
        title = item.title.ifBlank { "사례문제" },
        topicTitle = item.title.ifBlank { "사례문제" },
        grade = "",
        front = item.question,
        back = item.explanation,
        mnemonics = item.keywordList()
    )

    fun pickCaseQueue(context: Context, subject: String, period: Int, size: Int): List<Card> {
        val all = loadMockExams(context).filter {
            it.question.isNotBlank() && it.explanation.isNotBlank()
        }
        val scoped = all.filter { item ->
            val sub = canonicalizeSubject(item.subject)
            when (period) {
                1 -> sub in StudyProgressStore.periodSubjects(context, 1)
                2 -> sub in StudyProgressStore.periodSubjects(context, 2)
                else -> subject == ALL_SUBJECTS_KEY || sub == canonicalizeSubject(subject)
            }
        }
        val pool = (if (scoped.isEmpty()) all else scoped).shuffled()
        // 사례 안정(연속 좋음 3번)을 빨리 채우도록 급한 사례부터 낸다.
        // 안 푼 사례 → 직전에 틀린 사례 → 연속 좋음 1·2번 → 이미 안정인 사례.
        // 같은 순위 안에서는 마지막으로 푼 지 오래된 사례부터 낸다(안 푼 사례끼리는 섞인 순서).
        // 무작위로 뽑으면 같은 사례가 겹쳐서 한 바퀴가 훨씬 오래 걸리기 때문이다. 오늘 푼 사례는 가장 뒤가 된다.
        val counts = RecallStore.allRecallCounts(context)
        val streaks = RecallStore.goodStreaks(context)
        val lastAt = RecallStore.lastGradeAtMap(context)
        fun rank(card: Card): Int {
            val n = counts[card.id] ?: 0
            val streak = streaks[card.id] ?: 0
            return when {
                n <= 0 -> 0
                streak <= 0 -> 1
                streak < RecallStore.CASE_STABLE_STREAK -> 2
                else -> 3
            }
        }
        val cards = pool.map { toRecallCard(it) }
            .sortedWith(compareBy<Card>({ rank(it) }, { lastAt[it.id] ?: 0L }))
        val n = size.coerceAtLeast(1)
        // 문항이 적은 과목도 최소 한 문제는 나오게 한다. 과목마다 가장 급한 사례 하나씩을 먼저 확보하고
        // (자리가 모자라면 순위가 급한 과목부터), 남는 자리는 전체 순위대로 채운다.
        // 단, 사례가 전부 안정인 과목은 마지막으로 푼 지 7일이 지났을 때만 보장한다.
        val now = System.currentTimeMillis()
        val keepGapMs = 7L * 24 * 60 * 60 * 1000
        val firstOfSubject = cards
            .groupBy { canonicalizeSubject(it.subject) }
            .values
            .filter { list ->
                list.any { rank(it) < 3 } ||
                    now - (list.maxOf { lastAt[it.id] ?: 0L }) >= keepGapMs
            }
            .map { it.first() }
            .sortedBy { rank(it) }
            .take(n)
        val chosen = firstOfSubject.map { it.id }.toMutableSet()
        for (card in cards) {
            if (chosen.size >= n) break
            chosen.add(card.id)
        }
        return cards.filter { it.id in chosen }
    }

    /**
     * 과목에 맞는 사례문제를 하나 고른다.
     * 지난 시험에서 약하다고 표시한 사례가 있으면 그것을 먼저 낸다.
     * 그 외에는 이미 나온 문제를 해당 과목 풀을 다 돌기 전까지 다시 내지 않는다.
     * cards.json의 "민법-계약법"과 mock_exams.json의 "민법"처럼 이름이 달라도 맞춘다.
     */
    fun pickCase(context: Context, subject: String): MockExamItem? {
        val all = loadMockExams(context).filter {
            subjectsMatch(subject, it.subject) && it.question.isNotBlank()
        }
        if (all.isEmpty()) return null

        val book = read(context)
        val state = subjectState(book, subject)
        val retryId = state.retryId.orEmpty()
        val forced = all.firstOrNull { it.id == retryId }
        if (forced != null) {
            addUsed(state, forced.id)
            state.retryId = ""
            state.retryClearedAt = System.currentTimeMillis()
            write(context, book)
            return forced
        }
        if (retryId.isNotBlank()) {
            state.retryId = ""
            state.retryClearedAt = System.currentTimeMillis()
        }
        val used = state.used.orEmpty().toMutableSet()
        var pool = all.filter { it.id !in used }
        if (pool.isEmpty()) {
            state.cycle += 1
            state.used = mutableListOf()
            pool = all
        }
        val picked = pool.random()
        addUsed(state, picked.id)
        write(context, book)
        return picked
    }

    /** 제출 뒤 약하다고 체크한 사례. 그 과목의 다음 모의고사 1번에 다시 낸다. */
    fun noteWeakCase(context: Context, item: MockExamItem) {
        if (item.id.isBlank()) return
        val book = read(context)
        val state = subjectState(book, item.subject)
        state.retryId = item.id
        state.retryAt = System.currentTimeMillis()
        write(context, book)
    }

    /** 이 과목의 최근 모의고사 약술 주제. 오래된 시험, 바로 전 시험 순. 최대 2회. */
    fun recentShortSessions(context: Context, subject: String): List<Set<String>> {
        val state = subjectState(read(context), subject)
        return state.sessions.orEmpty()
            .sortedBy { it.at }
            .takeLast(2)
            .map { session -> session.topics.orEmpty().map { it.trim() }.filter { it.isNotBlank() }.toSet() }
            .filter { it.isNotEmpty() }
    }

    fun noteShortSession(context: Context, subject: String, topics: Collection<String>) {
        val fresh = topics.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (fresh.isEmpty()) return
        val book = read(context)
        val state = subjectState(book, subject)
        val sessions = state.sessions ?: mutableListOf()
        sessions.add(MockExamShortSession(fresh.toMutableList(), System.currentTimeMillis()))
        state.sessions = sessions.sortedBy { it.at }.takeLast(2).toMutableList()
        write(context, book)
    }

    fun isHollowJson(json: String): Boolean {
        if (json.isBlank()) return true
        val book = parse(json)
        return book.subjects.orEmpty().values.none { state ->
            state.used.orEmpty().any { it.isNotBlank() } ||
                state.retryId.orEmpty().isNotBlank() ||
                state.sessions.orEmpty().any { it.topics.orEmpty().any { topic -> topic.isNotBlank() } }
        }
    }

    fun mergeCloudJson(localJson: String, cloudJson: String): String {
        val local = parse(localJson)
        val cloud = parse(cloudJson)
        if (isHollowJson(localJson) && !isHollowJson(cloudJson)) return gson.toJson(normalize(cloud))
        if (isHollowJson(cloudJson) && !isHollowJson(localJson)) return gson.toJson(normalize(local))
        val out = MockExamBook(updatedAt = maxOf(local.updatedAt, cloud.updatedAt))
        val keys = local.subjects.orEmpty().keys + cloud.subjects.orEmpty().keys
        val subjects = mutableMapOf<String, MockExamSubjectState>()
        for (key in keys) {
            subjects[key] = mergeSubject(local.subjects?.get(key), cloud.subjects?.get(key))
        }
        out.subjects = subjects
        return gson.toJson(out)
    }

    private fun mergeSubject(a: MockExamSubjectState?, b: MockExamSubjectState?): MockExamSubjectState {
        if (a == null) return normalizeState(b ?: MockExamSubjectState())
        if (b == null) return normalizeState(a)
        val higher = if (a.cycle >= b.cycle) a else b
        val lower = if (a.cycle >= b.cycle) b else a
        val used = if (higher.cycle > lower.cycle) {
            higher.used.orEmpty()
        } else {
            (higher.used.orEmpty() + lower.used.orEmpty())
        }.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val retry = laterRetry(a, b)
        val sessions = (a.sessions.orEmpty() + b.sessions.orEmpty())
            .map { session ->
                MockExamShortSession(
                    session.topics.orEmpty().map { it.trim() }.filter { it.isNotBlank() }.distinct().toMutableList(),
                    session.at
                )
            }
            .filter { it.topics.orEmpty().isNotEmpty() }
            .sortedBy { it.at }
            .takeLast(2)
        return MockExamSubjectState(
            used.toMutableList(),
            higher.cycle,
            retry.first,
            retry.second,
            maxOf(a.retryClearedAt, b.retryClearedAt),
            sessions.toMutableList()
        )
    }

    /** 나중에 표시한 약점 사례를 남긴다. 그보다 늦게 이미 다시 냈으면 비운다. */
    private fun laterRetry(a: MockExamSubjectState, b: MockExamSubjectState): Pair<String, Long> {
        val best = listOf(a, b)
            .filter { it.retryId.orEmpty().isNotBlank() }
            .maxByOrNull { it.retryAt }
        val clearedAt = maxOf(a.retryClearedAt, b.retryClearedAt)
        if (best == null || clearedAt > best.retryAt) return "" to 0L
        return best.retryId.orEmpty() to best.retryAt
    }

    private fun subjectsMatch(a: String, b: String): Boolean =
        canonicalizeSubject(a) == canonicalizeSubject(b)

    private fun subjectKey(subject: String) = canonicalizeSubject(subject)

    private fun subjectState(book: MockExamBook, subject: String): MockExamSubjectState {
        val subjects = book.subjects ?: mutableMapOf<String, MockExamSubjectState>().also { book.subjects = it }
        val key = subjectKey(subject)
        return subjects[key] ?: MockExamSubjectState().also { subjects[key] = it }
    }

    private fun addUsed(state: MockExamSubjectState, id: String) {
        val used = state.used ?: mutableListOf()
        if (id !in used) used.add(id)
        state.used = used
    }

    private fun file(context: Context) = File(context.filesDir, FILE)

    private fun read(context: Context): MockExamBook {
        cached?.let { return it }
        val f = file(context)
        val book = if (f.exists()) parse(f.readText(Charsets.UTF_8)) else importPrefs(context)
        cached = book
        if (!f.exists() && !isHollowJson(gson.toJson(book))) write(context, book)
        return book
    }

    private fun write(context: Context, book: MockExamBook) {
        book.updatedAt = System.currentTimeMillis()
        cached = normalize(book)
        file(context).writeText(gson.toJson(cached), Charsets.UTF_8)
        AppPrefs.setLocalSyncTimestamp(context, book.updatedAt)
        FirebaseSyncManager.notifyProgressChanged(context)
    }

    /** 예전 기기 전용 기록을 한 번 파일로 옮긴다. */
    private fun importPrefs(context: Context): MockExamBook {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val book = MockExamBook()
        val subjects = mutableMapOf<String, MockExamSubjectState>()
        val now = System.currentTimeMillis()
        for ((key, value) in prefs.all) {
            val name = key?.toString().orEmpty()
            val subject = when {
                name.startsWith("used_") -> name.removePrefix("used_")
                name.startsWith("retry_") -> name.removePrefix("retry_")
                name.startsWith("shorts_") -> name.removePrefix("shorts_")
                else -> continue
            }
            if (subject.isBlank()) continue
            val state = subjects.getOrPut(subject) { MockExamSubjectState() }
            when {
                name.startsWith("used_") -> {
                    val ids = (value as? Set<*>)?.map { it.toString() } ?: emptyList()
                    state.used = ids.filter { it.isNotBlank() }.toMutableList()
                }
                name.startsWith("retry_") -> {
                    val id = value?.toString().orEmpty()
                    if (id.isNotBlank()) {
                        state.retryId = id
                        state.retryAt = now
                    }
                }
                name.startsWith("shorts_") -> {
                    val raw = value?.toString().orEmpty()
                    val sessions = raw.split('\u0002').mapIndexedNotNull { index, part ->
                        val topics = part.split('\u0001').map { it.trim() }.filter { it.isNotBlank() }
                        if (topics.isEmpty()) null else MockExamShortSession(topics.toMutableList(), now - (2 - index))
                    }
                    state.sessions = sessions.toMutableList()
                }
            }
        }
        book.subjects = subjects
        return book
    }

    private fun parse(json: String): MockExamBook {
        if (json.isBlank()) return MockExamBook()
        return try {
            normalize(gson.fromJson(json, MockExamBook::class.java) ?: MockExamBook())
        } catch (_: Exception) {
            MockExamBook()
        }
    }

    private fun normalize(book: MockExamBook): MockExamBook {
        if (book.subjects == null) book.subjects = mutableMapOf()
        book.subjects?.values?.forEach { normalizeState(it) }
        return book
    }

    private fun normalizeState(state: MockExamSubjectState): MockExamSubjectState {
        if (state.used == null) state.used = mutableListOf()
        if (state.retryId == null) state.retryId = ""
        if (state.sessions == null) state.sessions = mutableListOf()
        state.sessions?.forEach { if (it.topics == null) it.topics = mutableListOf() }
        return state
    }
}
