package com.example.adminmemo

import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.util.UUID

data class DailyQuest(
    val id: String = "",
    val date: String = "",
    val type: String = DailyQuestStore.TYPE_WRITE,
    val cardId: String = "",
    val title: String = "",
    val subject: String = "",
    val hint: String = "",
    val target: Int = 1,
    var progress: Int = 0
) {
    val done: Boolean get() = progress >= target
}

data class QuestDaySnap(
    var date: String = "",
    var recallDone: Boolean = false,
    var quests: MutableList<DailyQuest> = mutableListOf(),
    var gradedIds: MutableList<String> = mutableListOf()
) {
    fun allDone(): Boolean = quests.isNotEmpty() && quests.all { it.done }
    fun anyDone(): Boolean = quests.any { it.done }
    fun gradedCount(): Int = gradedIds.distinct().size
    fun hasRecall(): Boolean = recallDone || gradedCount() > 0 || quests.isNotEmpty()
}

private data class QuestBook(
    var date: String = "",
    var gradedIds: MutableList<String> = mutableListOf(),
    var quests: MutableList<DailyQuest> = mutableListOf(),
    var recallDone: Boolean = false,
    var days: MutableMap<String, QuestDaySnap> = mutableMapOf(),
    var backlog: MutableList<DailyQuest> = mutableListOf(),
    var retrainIds: MutableList<String> = mutableListOf(),
    /** 오늘 일부러 덜어 낸 퀘스트("날짜|종류|장 id"). 다른 기기와 합칠 때 되살아나지 않게 한다. */
    var dropped: MutableList<String> = mutableListOf()
)

object DailyQuestStore {
    const val TYPE_WRITE = "write"
    const val TYPE_LISTEN = "listen"
    const val TYPE_BODY = "body"
    const val HINT_BODY = "제목만 보고 목차·문장 전부"
    const val HINT_KEEP = "인출 유지"
    const val HINT_CASE = "사례 · 다시 써 보기"

    fun isKeepQuest(q: DailyQuest): Boolean = q.hint.contains(HINT_KEEP)
    private const val FILE = "recall_quests.json"
    private const val BACKLOG_CAP = 20
    private val gson = Gson()
    @Volatile private var cached: QuestBook? = null

    fun invalidateCache() {
        cached = null
    }

    private fun file(context: Context) = File(context.filesDir, FILE)

    private fun read(context: Context): QuestBook = ProgressGate.run {
        val today = TodayTtsStore.todayKey()
        cached?.let { book ->
            if (TodayTtsStore.canonKey(book.date) == today) {
                val moved = reclaimTodayQuests(context, book, today)
                val closed = closeQuestsFinishedEarlier(context, book)
                val dropped = dropYesterdayStudyFromToday(context, book)
                val stale = dropStaleDoneQuests(book, today)
                if (moved || closed || dropped || stale) writeFile(context, book, notify = false)
                return book
            }
            val rolled = roll(context, book)
            closeQuestsFinishedEarlier(context, rolled)
            dropYesterdayStudyFromToday(context, rolled)
            dropStaleDoneQuests(rolled, today)
            writeFile(context, rolled, notify = false)
            return rolled
        }
        val f = file(context)
        val book = if (!f.exists()) {
            QuestBook(today)
        } else {
            try {
                val parsed = gson.fromJson(f.readText(Charsets.UTF_8), QuestBook::class.java) ?: QuestBook()
                normalize(parsed)
                roll(context, parsed)
            } catch (_: Exception) {
                QuestBook(today)
            }
        }
        cached = book
        val ready = if (TodayTtsStore.canonKey(book.date) != today) roll(context, book) else book
        val moved = reclaimTodayQuests(context, ready, today)
        val closed = closeQuestsFinishedEarlier(context, ready)
        val dropped = dropYesterdayStudyFromToday(context, ready)
        val stale = dropStaleDoneQuests(ready, today)
        if (ready !== book || moved || closed || dropped || stale) writeFile(context, ready, notify = false)
        return ready
    }

    private fun staleDoneQuest(q: DailyQuest, today: String): Boolean {
        if (!q.done) return false
        val dated = TodayTtsStore.canonKey(q.date)
        return dated.isNotBlank() && dated < today
    }

    /** 지난날에 이미 끝낸 퀘스트가 오늘 목록에 체크된 채로 다시 들어오지 않게 한다. */
    private fun dropStaleDoneQuests(book: QuestBook, today: String): Boolean {
        if (TodayTtsStore.canonKey(book.date) != today) return false
        val oldIds = book.days
            .filter { (k, _) ->
                val key = TodayTtsStore.canonKey(k)
                key.isNotBlank() && key < today
            }
            .values
            .flatMap { it.quests.orEmpty() }
            .map { it.id }
            .filter { it.isNotBlank() }
            .toSet()
        val before = book.quests.map { it.id }
        book.quests.removeAll { q ->
            if (!q.done) return@removeAll false
            val dated = TodayTtsStore.canonKey(q.date)
            (dated.isNotBlank() && dated < today) || (q.id.isNotBlank() && q.id in oldIds)
        }
        return book.quests.map { it.id } != before
    }

    private fun normalize(book: QuestBook) {
        book.gradedIds = book.gradedIds ?: mutableListOf()
        book.quests = book.quests ?: mutableListOf()
        book.days = book.days ?: mutableMapOf()
        book.backlog = book.backlog ?: mutableListOf()
        book.retrainIds = book.retrainIds ?: mutableListOf()
        book.dropped = book.dropped ?: mutableListOf()
        if (book.date.isNotBlank()) book.date = TodayTtsStore.canonKey(book.date)
        book.quests = canonQuestList(book.quests)
        book.backlog = canonQuestList(book.backlog)
        val days = mutableMapOf<String, QuestDaySnap>()
        book.days.forEach { (k, snap) ->
            snap.date = TodayTtsStore.canonKey(snap.date.ifBlank { k })
            snap.quests = canonQuestList(snap.quests ?: mutableListOf())
            snap.gradedIds = snap.gradedIds ?: mutableListOf()
            snap.quests.removeAll { it.type == TYPE_LISTEN }
            val key = TodayTtsStore.canonKey(k)
            days[key] = if (days[key] == null) snap else mergeDay(days[key], snap)
        }
        book.days = days
        book.quests.removeAll { it.type == TYPE_LISTEN }
        book.backlog.removeAll { it.type == TYPE_LISTEN }
    }

    private fun canonQuestList(list: MutableList<DailyQuest>): MutableList<DailyQuest> =
        list.map { q ->
            if (q.date.isBlank()) q else q.copy(date = TodayTtsStore.canonKey(q.date))
        }.toMutableList()

    private fun reclaimTodayQuests(context: Context, book: QuestBook, today: String): Boolean {
        val before = book.quests.map { it.id } to book.backlog.map { it.id }
        val have = book.quests.map { it.type + "|" + it.cardId }.toMutableSet()
        fun take(q: DailyQuest) {
            if (q.done || q.type == TYPE_LISTEN) return
            val key = q.type + "|" + q.cardId
            if (key in have) return
            book.quests.add(q.copy(date = today))
            have.add(key)
        }
        book.days[today]?.quests.orEmpty().forEach(::take)
        val prev = TodayTtsStore.previousKey(today)
        val recalledToday = book.recallDone ||
            book.days[today]?.recallDone == true ||
            book.gradedIds.isNotEmpty() ||
            RecallStore.exportTodayMarks(context).isNotEmpty() ||
            StudyWeekStore.dayRecalled(context, today).isNotEmpty()
        val fromSnaps = (listOfNotNull(book.days[today]) +
            book.days.values.filter { TodayTtsStore.canonKey(it.date) == today })
            .flatMap { it.quests }
        val todayWasEmpty = book.quests.isEmpty()
        val finishedKeys = (fromSnaps + book.days[prev]?.quests.orEmpty())
            .filter { it.done && it.cardId.isNotBlank() }
            .map { it.type + "|" + it.cardId }
            .toSet()
        val keepBacklog = mutableListOf<DailyQuest>()
        book.backlog.forEach { q ->
            val dated = TodayTtsStore.canonKey(q.date)
            val fromToday = dated == today || (dated.isBlank() && recalledToday)
            val fromRecentSnap = recalledToday && todayWasEmpty &&
                fromSnaps.any { it.type == q.type && it.cardId == q.cardId }
            val alreadyFinished = (q.type + "|" + q.cardId) in finishedKeys
            if (!q.done && !alreadyFinished && (fromToday || fromRecentSnap)) take(q)
            else keepBacklog.add(q)
        }
        book.backlog = keepBacklog
        if (book.quests.isNotEmpty()) book.date = today
        return before != (book.quests.map { it.id } to book.backlog.map { it.id })
    }

    private fun roll(context: Context, book: QuestBook): QuestBook {
        val today = TodayTtsStore.todayKey()
        book.date = TodayTtsStore.canonKey(book.date)
        snapshot(book)
        if (book.date == today) {
            reclaimTodayQuests(context, book, today)
            return book
        }
        val undone = book.quests.filter { !it.done && it.type != TYPE_LISTEN }
        val stay = undone.filter { TodayTtsStore.canonKey(it.date.ifBlank { book.date }) == today }
        // 인출 유지 퀘스트는 하루치라서 못 끝내도 밀린 퀘스트로 넘기지 않는다.
        val aged = undone.filter { q -> stay.none { it.id == q.id } && !isKeepQuest(q) }
        val next = QuestBook(
            date = today,
            recallDone = stay.isNotEmpty() || book.days[today]?.recallDone == true,
            gradedIds = (book.days[today]?.gradedIds ?: mutableListOf()).toMutableList(),
            quests = stay.map { it.copy(date = today) }.toMutableList(),
            days = book.days,
            backlog = compactBacklog(aged + book.backlog),
            retrainIds = mutableListOf()
        )
        reclaimTodayQuests(context, next, today)
        return next
    }

    private fun compactBacklog(items: List<DailyQuest>): MutableList<DailyQuest> {
        val map = linkedMapOf<String, DailyQuest>()
        items.forEach { q ->
            if (q.type == TYPE_LISTEN) return@forEach
            val key = q.type + "|" + q.cardId
            val old = map[key]
            if (old == null || q.progress > old.progress) map[key] = q.copy()
        }
        val open = map.values.filter { !it.done }.take(BACKLOG_CAP)
        val closed = map.values.filter { it.done }.takeLast(40)
        return (open + closed).toMutableList()
    }

    private fun snapshot(book: QuestBook) {
        if (book.date.isBlank()) return
        book.days[book.date] = QuestDaySnap(
            date = book.date,
            recallDone = book.recallDone,
            quests = book.quests.map { it.copy() }.toMutableList(),
            gradedIds = book.gradedIds.distinct().toMutableList()
        )
        pruneDays(book)
    }

    private fun pruneDays(book: QuestBook) {
        if (book.days.size <= 90) return
        val keep = book.days.keys.sortedDescending().take(90).toSet()
        book.days.keys.filter { it !in keep }.forEach { book.days.remove(it) }
    }

    private fun write(context: Context, book: QuestBook) {
        writeFile(context, book, notify = true)
    }

    private fun writeFile(context: Context, book: QuestBook, notify: Boolean) = ProgressGate.run {
        snapshot(book)
        cached = book
        file(context).writeText(gson.toJson(book), Charsets.UTF_8)
        if (notify) {
            AppPrefs.setLocalSyncTimestamp(context, System.currentTimeMillis())
            FirebaseSyncManager.notifyProgressChanged(context)
        }
    }

    fun recallDoneToday(context: Context): Boolean {
        if (RecallSessionStore.openToday(context)) return false
        val book = read(context)
        val today = TodayTtsStore.todayKey()
        if (book.recallDone || book.days[today]?.recallDone == true) return true
        val hadWork = book.quests.isNotEmpty() || book.gradedIds.isNotEmpty()
        if (!hadWork && !RecallSessionStore.completedToday(context)) return false
        book.recallDone = true
        book.days[today]?.recallDone = true
        writeFile(context, book, notify = false)
        return true
    }

    fun forceRecallUndone(context: Context) {
        val book = read(context)
        val today = TodayTtsStore.todayKey()
        val snap = book.days[today]
        if (!book.recallDone && snap?.recallDone != true) return
        book.recallDone = false
        if (snap != null) snap.recallDone = false
        writeFile(context, book, notify = false)
    }

    fun guardOpenRecallSession(context: Context) {
        if (!RecallSessionStore.openToday(context)) return
        forceRecallUndone(context)
    }

    fun everRecallDone(context: Context): Boolean {
        val book = read(context)
        return book.recallDone || book.days.values.any { it.recallDone }
    }

    fun todayQuests(context: Context): List<DailyQuest> = ProgressGate.run {
        read(context).quests.toList()
    }

    fun openQuests(context: Context): List<DailyQuest> = todayQuests(context).filter { !it.done }

    fun backlog(context: Context): List<DailyQuest> = ProgressGate.run {
        read(context).backlog.filter { !it.done }
    }

    fun daySnap(context: Context, date: String): QuestDaySnap? = ProgressGate.run {
        val key = TodayTtsStore.canonKey(date)
        val book = read(context)
        if (key == TodayTtsStore.canonKey(book.date)) return todaySnap(book)
        return book.days[key]
    }

    fun monthSnaps(context: Context, year: Int, month1: Int): List<QuestDaySnap> {
        val prefix = "$year-$month1-"
        val book = read(context)
        val out = mutableListOf<QuestDaySnap>()
        book.days.forEach { (k, v) ->
            val key = TodayTtsStore.canonKey(k)
            if (key.startsWith(prefix) || monthKeyMatch(key, year, month1)) {
                out.add(v.copy(date = key.ifBlank { v.date }))
            }
        }
        if (book.date.let { monthKeyMatch(it, year, month1) }) {
            out.removeAll { TodayTtsStore.canonKey(it.date) == TodayTtsStore.canonKey(book.date) }
            out.add(todaySnap(book))
        }
        return out.distinctBy { TodayTtsStore.canonKey(it.date) }
    }

    fun overlayHitsFromWeek(context: Context) {
        val hits = StudyWeekStore.recentHitKeys(context, 14)
        val today = TodayTtsStore.todayKey()
        hits.forEach { key ->
            overlayToday(
                context,
                key,
                recallDone = key != today,
                gradedIds = emptyList(),
                quests = emptyList()
            )
        }
        guardOpenRecallSession(context)
    }

    private fun todaySnap(book: QuestBook) = QuestDaySnap(
        date = book.date,
        recallDone = book.recallDone,
        quests = book.quests.map { it.copy() }.toMutableList(),
        gradedIds = book.gradedIds.distinct().toMutableList()
    )

    private fun monthKeyMatch(key: String, year: Int, month1: Int): Boolean {
        val p = key.split("-")
        if (p.size < 2) return false
        return p[0].toIntOrNull() == year && p[1].toIntOrNull() == month1
    }

    fun gradedToday(context: Context): Int = read(context).gradedIds.distinct().size

    fun gradedIdsByDay(context: Context): Map<String, List<String>> {
        val book = read(context)
        val out = mutableMapOf<String, MutableList<String>>()
        fun add(day: String, ids: List<String>?) {
            if (day.isBlank()) return
            val list = out.getOrPut(day) { mutableListOf() }
            ids.orEmpty().forEach { id ->
                if (id.isNotBlank() && id !in list) list.add(id)
            }
        }
        book.days.forEach { (k, v) ->
            add(k, v.gradedIds)
            add(v.date, v.gradedIds)
        }
        add(book.date, book.gradedIds)
        return out
    }

    fun todayGradedIds(context: Context): List<String> = read(context).gradedIds.distinct()

    fun mergeQuestLists(lists: List<List<DailyQuest>>, preferFresh: Boolean): MutableList<DailyQuest> {
        val map = linkedMapOf<String, DailyQuest>()
        lists.forEach { list ->
            list.forEach { q ->
                val key = q.type + "|" + q.cardId
                val old = map[key]
                map[key] = if (old == null) q.copy() else pickQuest(old, q, preferFresh)
            }
        }
        return map.values.toMutableList()
    }

    fun pickQuest(old: DailyQuest, incoming: DailyQuest, preferFresh: Boolean): DailyQuest {
        if (incoming.progress != old.progress) {
            return if (incoming.progress > old.progress) incoming.copy() else old.copy()
        }
        if (old.done != incoming.done) {
            return if (old.done) old.copy() else incoming.copy()
        }
        return old.copy()
    }

    fun overlayToday(
        context: Context,
        date: String,
        recallDone: Boolean,
        gradedIds: Collection<String>,
        quests: List<DailyQuest>
    ) = ProgressGate.run {
        if (date.isBlank()) return
        val book = read(context)
        val today = TodayTtsStore.todayKey()
        fun mergeQuests(into: MutableList<DailyQuest>, extra: List<DailyQuest>, liveToday: Boolean) {
            val merged = mergeQuestLists(listOf(into, extra), preferFresh = liveToday)
            into.clear()
            into.addAll(merged)
        }
        if (TodayTtsStore.canonKey(date) == today) {
            if (recallDone && !RecallSessionStore.openToday(context)) book.recallDone = true
            gradedIds.forEach { id -> if (id.isNotBlank() && id !in book.gradedIds) book.gradedIds.add(id) }
            mergeQuests(
                book.quests,
                quests.filterNot { staleDoneQuest(it, today) },
                liveToday = true
            )
            dropStaleDoneQuests(book, today)
            applyDropped(book, today)
            writeFile(context, book, notify = false)
            return
        }
        val snap = book.days[date] ?: QuestDaySnap(date = date)
        if (recallDone) snap.recallDone = true
        snap.gradedIds = (snap.gradedIds + gradedIds).distinct().toMutableList()
        mergeQuests(snap.quests, quests, liveToday = false)
        book.days[date] = snap
        writeFile(context, book, notify = false)
    }

    fun noteGraded(context: Context, cardId: String) {
        val book = read(context)
        if (cardId !in book.gradedIds) book.gradedIds.add(cardId)
        write(context, book)
    }

    fun questForCard(context: Context, cardId: String, type: String = TYPE_WRITE): DailyQuest? =
        (todayQuests(context) + backlog(context)).firstOrNull { it.cardId == cardId && it.type == type && !it.done }

    fun openQuestForCard(context: Context, cardId: String): DailyQuest? {
        val open = (todayQuests(context) + backlog(context)).filter { it.cardId == cardId && !it.done }
        return open.firstOrNull { it.type == TYPE_BODY } ?: open.firstOrNull()
    }

    fun kindLabel(q: DailyQuest): String = when (q.type) {
        TYPE_BODY -> "제목만 보고 목차·문장 전부"
        TYPE_LISTEN -> "듣기"
        else -> "제목만 보고 목차·문장"
    }

    fun bump(context: Context, questId: String, by: Int = 1): DailyQuest? = ProgressGate.run {
        val book = read(context)
        val q = book.quests.firstOrNull { it.id == questId }
            ?: book.backlog.firstOrNull { it.id == questId }
            ?: return null
        q.progress = (q.progress + by).coerceAtMost(q.target)
        if (q.done) closeSameCard(book, q)
        write(context, book)
        return q
    }

    fun setDone(context: Context, questId: String, done: Boolean) {
        val book = read(context)
        val q = book.quests.firstOrNull { it.id == questId }
            ?: book.backlog.firstOrNull { it.id == questId }
            ?: return
        q.progress = if (done) q.target else 0
        if (q.done) closeSameCard(book, q)
        write(context, book)
    }

    /** 같은 장을 끝냈으면 오늘 목록과 밀린 목록의 남은 복사본도 닫는다. */
    private fun closeSameCard(book: QuestBook, doneQuest: DailyQuest) {
        if (doneQuest.cardId.isBlank()) return
        val key = doneQuest.type + "|" + doneQuest.cardId
        fun close(list: MutableList<DailyQuest>) {
            list.forEach { other ->
                if (!other.done && other.type + "|" + other.cardId == key) {
                    other.progress = other.target.coerceAtLeast(1)
                }
            }
        }
        close(book.quests)
        close(book.backlog)
    }

    /**
     * 이미 끝낸 장이 진행 0인 복사본으로 남아 있으면 닫는다.
     * 그 뒤에 다시 틀린 장은 lastWeakAt이 더 새로워서 그대로 둔다.
     */
    private fun closeQuestsFinishedEarlier(context: Context, book: QuestBook): Boolean {
        val finishedOn = mutableMapOf<String, String>()
        fun note(q: DailyQuest, fallback: String) {
            if (!q.done || q.cardId.isBlank()) return
            val key = q.type + "|" + q.cardId
            val date = TodayTtsStore.canonKey(q.date.ifBlank { fallback })
            if (date.isBlank()) return
            val prev = finishedOn[key]
            if (prev == null || date > prev) finishedOn[key] = date
        }
        book.days.forEach { (k, snap) ->
            val fallback = snap.date.ifBlank { k }
            snap.quests.orEmpty().forEach { note(it, fallback) }
        }
        book.quests.forEach { note(it, book.date) }
        if (finishedOn.isEmpty()) return false
        var changed = false
        fun closeIfStale(q: DailyQuest) {
            if (q.done || q.cardId.isBlank()) return
            val finished = finishedOn[q.type + "|" + q.cardId] ?: return
            val weak = RecallStore.lastWeakAt(context, q.cardId)
            if (weak > TodayTtsStore.endMillisOfKey(finished)) return
            q.progress = q.target.coerceAtLeast(1)
            changed = true
        }
        book.quests.forEach(::closeIfStale)
        book.backlog.forEach(::closeIfStale)
        return changed
    }

    /** 어제 학습한 장과 '어제 미흡' 복습은 오늘 퀘스트에 두지 않는다. */
    private fun dropYesterdayStudyFromToday(context: Context, book: QuestBook): Boolean {
        val today = TodayTtsStore.todayKey()
        if (TodayTtsStore.canonKey(book.date) != today) return false
        val yesterday = StudyWeekStore.dayRecalled(context, TodayTtsStore.previousKey(today)).toSet()
        val todayIds = StudyWeekStore.dayRecalled(context, today).toSet() + book.gradedIds
        val before = book.quests.map { it.id }
        book.quests.removeAll { q ->
            !q.done &&
                !q.hint.contains("모의고사") &&
                (q.hint.contains("어제 미흡") || (q.cardId in yesterday && q.cardId !in todayIds))
        }
        return book.quests.map { it.id } != before
    }

    fun markListenDone(context: Context) {
        val book = read(context)
        book.quests.filter { it.type == TYPE_LISTEN }.forEach { it.progress = it.target }
        book.backlog.filter { it.type == TYPE_LISTEN }.forEach { it.progress = it.target }
        book.backlog.removeAll { it.type == TYPE_LISTEN && it.done }
        write(context, book)
    }

    fun listenIds(context: Context): List<String> =
        (todayQuests(context) + backlog(context))
            .filter { it.type == TYPE_LISTEN && !it.done }
            .map { it.cardId }
            .filter { it.isNotBlank() }

    fun writeCardIds(context: Context): List<String> =
        (todayQuests(context) + backlog(context))
            .filter { it.type == TYPE_WRITE || it.type == TYPE_BODY }
            .filter { !it.done }
            .map { it.cardId }

    fun openQuestCardIds(context: Context): Set<String> =
        (todayQuests(context) + backlog(context))
            .filter { !it.done }
            .map { it.cardId }
            .filter { it.isNotBlank() }
            .toSet()

    fun retrainIds(context: Context): List<String> = read(context).retrainIds.filter { it.isNotBlank() }

    fun writesDoneToday(context: Context): Boolean {
        val qs = todayQuests(context).filter { it.type == TYPE_WRITE || it.type == TYPE_BODY }
        return qs.isNotEmpty() && qs.all { it.done }
    }

    fun questsCompleteToday(context: Context): Boolean {
        if (RecallSessionStore.openToday(context)) return false
        val qs = todayQuests(context)
        if (qs.isNotEmpty()) return qs.all { it.done }
        return recallDoneToday(context)
    }

    fun clearRetrain(context: Context) {
        val book = read(context)
        if (book.retrainIds.isEmpty()) return
        book.retrainIds.clear()
        write(context, book)
    }

    fun dismissOpenQuestsForCard(context: Context, cardId: String) {
        if (cardId.isBlank()) return
        val book = read(context)
        var changed = false
        fun close(list: MutableList<DailyQuest>) {
            list.forEach { q ->
                if (q.cardId == cardId && !q.done) {
                    q.progress = q.target
                    changed = true
                }
            }
        }
        close(book.quests)
        close(book.backlog)
        if (book.retrainIds.removeAll { it == cardId }) changed = true
        if (changed) write(context, book)
    }

    fun failHint(kind: Int): String = when (kind) {
        RecallStore.FAIL_TIP -> "단어만 안 나옴 · 제목만 보고 막힌 문장"
        RecallStore.FAIL_STRUCTURE -> "목차부터 다시 · 제목만 보고 전부 쓰기"
        else -> "제목만 보고 목차·문장"
    }

    /**
     * 3페이즈: 사례만 풀다 인출한 장을 잊지 않도록, 인출 복습 퀘스트를 하루 정해진 수만큼 끼워 넣는다.
     * 개수는 학습분량 관리의 "퀘스트 인출 30분당 문제 수"와 퀘스트 인출 시간으로 정해지고(오늘 인출 장수),
     * 하루에 한 번 채우면 더 만들지 않는다.
     */
    fun addPhaseKeepQuests(context: Context) {
        if (PhaseStore.current(context) < 3) return
        if (RecallSessionStore.openToday(context)) return
        val book = read(context)
        // 4페이즈는 오늘 올라온 사례 복습 퀘스트가 차지하는 시간만큼 인출 유지를 줄인다.
        val caseShare = if (PhaseStore.current(context) == 4) {
            book.quests.count { isCaseQuest(it) } * StudyLoadStore.caseEquivCards(context) +
                book.quests.count { isExamWeakQuest(it) }
        } else 0
        // 오늘 이미 만든 인출 유지 퀘스트(푼 것 포함)는 퀘스트 목록에서 센다. 기기가 달라도 같은 값이 나온다.
        val keepToday = book.quests.count { isKeepQuest(it) }
        val need = StudyLoadStore.todayCards(context) - caseShare - keepToday
        if (need <= 0) return
        val have = (book.quests + book.backlog).map { it.cardId }.toMutableSet()
        have.addAll(book.gradedIds)
        have.addAll(book.dropped.map { it.substringAfterLast('|') })
        val picks = PhaseStore.pickKeepCards(context, have, need)
        if (picks.isEmpty()) return
        val today = TodayTtsStore.todayKey()
        picks.forEach { card ->
            book.quests.add(writeQuest(today, card, target = 1, hint = "$HINT_KEEP · 잊기 전에 한 번 더"))
        }
        write(context, book)
    }

    fun isCaseQuest(q: DailyQuest): Boolean = q.cardId.startsWith("case_")

    /**
     * 3·4페이즈: 사례 인출에서 못 풂·반만 푼 사례를 퀘스트로 올린다. 이미 열려 있는 사례 퀘스트는 중복해서 만들지 않는다.
     * 사례는 개념 장이 아니라 사례 문항(case_…)이라 퀘스트에서 열면 사례 인출 화면으로 간다.
     */
    fun addCaseWeakQuests(context: Context, results: List<Pair<Card, Int>>) {
        if (PhaseStore.current(context) < 3) return
        val weak = results
            .filter { it.first.id.startsWith("case_") }
            .groupBy { it.first.id }
            .map { (_, rows) -> rows.last() }
            .filter { it.second != RecallStore.GRADE_GOOD }
            .map { it.first }
        if (weak.isEmpty()) return
        addCaseQuests(context, weak)
    }

    /** 모의고사에서 약하다고 체크한 사례를 퀘스트로 올린다. 올린 개수를 돌려준다. */
    fun addCaseQuestForItems(context: Context, items: List<MockExamItem>): Int {
        if (PhaseStore.current(context) < 3) return 0
        return addCaseQuests(context, items.map { MockExamRepository.toRecallCard(it) })
    }

    private fun addCaseQuests(context: Context, cards: List<Card>): Int {
        val book = read(context)
        val have = (book.quests + book.backlog).filter { !it.done }.map { it.cardId }.toMutableSet()
        // 4페이즈는 하루 사례 복습 퀘스트에 상한(남는 시간 × 사례 비율)이 있다.
        val phase4 = PhaseStore.current(context) == 4
        var room = if (phase4) {
            (StudyLoadStore.todayExamCaseCap(context) - book.quests.count { isCaseQuest(it) }).coerceAtLeast(0)
        } else Int.MAX_VALUE
        var added = 0
        cards.distinctBy { it.id }.forEach { card ->
            if (card.id in have || room <= 0) return@forEach
            book.quests.removeAll { it.cardId == card.id && it.done }
            book.quests.add(writeQuest(book.date, card, target = 1, hint = HINT_CASE))
            have.add(card.id)
            added++
            room--
        }
        if (added > 0 && phase4) {
            // 사례가 들어온 만큼, 아직 안 푼 인출 유지 퀘스트를 뒤에서부터 덜어 총 시간을 맞춘다.
            trimKeepQuests(context, book, added * StudyLoadStore.caseEquivCards(context))
        }
        if (added > 0) write(context, book)
        return added
    }

    fun addDueCurveQuests(context: Context) = ProgressGate.run {
        // 3·4페이즈의 복습 기한은 인출 유지 퀘스트(곡선 순서)가 맡는다.
        if (PhaseStore.current(context) >= 3) return
        if (RecallSessionStore.openToday(context)) return
        val book = read(context)
        if (!book.recallDone) return
        if (book.quests.isNotEmpty() && book.quests.all { it.done }) return
        val before = book.quests.map { it.id }
        enforceQuestBudget(book, context)
        val budget = todayQuestBudget(context)
        val curveUsed = book.quests.count { isCurveQuest(it) }
        val assigned = book.quests.size
        val room = (budget - assigned)
            .coerceAtMost(curveCap(context) - curveUsed)
            .coerceAtLeast(0)
        var added = 0
        if (room > 0) {
            val have = (book.quests + book.backlog).map { it.cardId }.toMutableSet()
            have.addAll(questDoneSinceWeakIds(book, context))
            val pairs = RecallStore.curveReviewCards(context)
            val labelBy = pairs.associate { it.first.id to it.second }
            for (card in pickByChance(context, pairs.map { it.first }.filter { it.id !in have }, room)) {
                val label = labelBy[card.id] ?: continue
                val hint = "$label · 복습 기한"
                book.quests.add(
                    if (isSeriousCard(context, card, missCount = 0, selfMiss = 0))
                        bodyQuest(book.date, card, hint = "$hint · $HINT_BODY")
                    else writeQuest(book.date, card, target = 1, hint = hint)
                )
                have.add(card.id)
                added++
            }
        }
        if (added > 0 || book.quests.map { it.id } != before) write(context, book)
    }

    /** 복습 기한 퀘스트는 호출마다가 아니라 하루 curveCap까지만. 완료분은 자르지 않는다. */
    private fun enforceQuestBudget(book: QuestBook, context: Context) {
        val budget = todayQuestBudget(context)
        val cap = curveCap(context)
        fun dropLastOpen(predicate: (DailyQuest) -> Boolean, n: Int) {
            if (n <= 0) return
            val idx = book.quests.withIndex()
                .filter { !it.value.done && predicate(it.value) }
                .map { it.index }
                .takeLast(n)
                .toSet()
            if (idx.isEmpty()) return
            book.quests = book.quests.filterIndexed { i, _ -> i !in idx }.toMutableList()
        }
        val curveOpen = book.quests.count { !it.done && isCurveQuest(it) }
        if (curveOpen > cap) dropLastOpen(::isCurveQuest, curveOpen - cap)
        val open = book.quests.count { !it.done }
        if (open > budget) {
            val extra = open - budget
            dropLastOpen(::isCurveQuest, extra)
            val still = book.quests.count { !it.done } - budget
            val newToday = StudyWeekStore.todayNewIds(context)
            if (still > 0) {
                dropLastOpen(
                    { isBoostQuest(it) && it.cardId !in newToday && !it.hint.contains("신규") },
                    still
                )
            }
        }
    }

    /** 약점 이후에 퀘스트를 끝낸 장은 복습 기한으로 다시 넣지 않는다. */
    private fun questDoneSinceWeakIds(book: QuestBook, context: Context): Set<String> {
        val out = mutableSetOf<String>()
        fun consider(dateKey: String, q: DailyQuest) {
            if (!q.done || q.cardId.isBlank()) return
            val weak = RecallStore.lastWeakAt(context, q.cardId)
            val doneAt = TodayTtsStore.endMillisOfKey(dateKey)
            if (doneAt >= weak) out.add(q.cardId)
        }
        val today = TodayTtsStore.todayKey()
        book.quests.forEach { consider(it.date.ifBlank { today }, it) }
        book.days.forEach { (key, snap) ->
            snap.quests.forEach { consider(snap.date.ifBlank { key }, it) }
        }
        return out
    }

    private fun isCurveQuest(q: DailyQuest): Boolean = q.hint.contains("복습 기한")

    fun isBoostQuest(q: DailyQuest): Boolean =
        q.hint.contains("보강") || q.hint.contains("보충")

    fun openBoostCount(context: Context): Int =
        todayQuests(context).count { isBoostQuest(it) && !it.done }

    fun appendBoostFromSession(
        context: Context,
        results: List<Pair<Card, Int>>,
        selfMissByCard: Map<String, Int> = emptyMap(),
        failKindByCard: Map<String, Int> = emptyMap()
    ) {
        val book = read(context)
        val lastByCard = results
            .groupBy { it.first.id }
            .map { (_, rows) -> rows.last() }
        val miss = lastByCard.filter { it.second == RecallStore.GRADE_MISS }.map { it.first }
            .distinctBy { it.id }
        val half = lastByCard.filter { it.second == RecallStore.GRADE_HALF }.map { it.first }
            .distinctBy { it.id }
            .filter { h -> miss.none { it.id == h.id } }
        fun kindOf(card: Card) = failKindByCard[card.id]
            ?: RecallStore.lastFailKind(context, card.id)
        val have = book.quests.filter { !it.done }.map { it.cardId }.toMutableSet()
        val newToday = StudyWeekStore.todayNewIds(context)
        val boostNew = lastByCard.map { it.first }
            .distinctBy { it.id }
            .filter { !it.id.startsWith("case_") && it.id in newToday }
        fun addFor(card: Card, newCard: Boolean) {
            if (card.id in have) return
            book.quests.removeAll { it.cardId == card.id && it.done }
            val tag = if (newCard) "보강 · 신규" else "보강"
            val hint = "$tag · ${failHint(kindOf(card))}"
            book.quests.add(
                if (isSeriousCard(context, card, missCount = 1, selfMiss = selfMissByCard[card.id] ?: 0))
                    bodyQuest(book.date, card, hint = "$tag · $HINT_BODY")
                else writeQuest(book.date, card, target = 1, hint = hint)
            )
            have.add(card.id)
        }
        boostNew.forEach { addFor(it, true) }
        miss.forEach { addFor(it, it.id in newToday) }
        half.forEach { addFor(it, it.id in newToday) }
        val extraIds = (boostNew + miss + half).map { it.id }
        extraIds.forEach { id ->
            if (id !in book.retrainIds) book.retrainIds.add(id)
        }
        write(context, book)
    }

    private fun isExamWeakQuest(q: DailyQuest): Boolean = q.hint.startsWith("모의고사")

    /** 아직 안 푼 인출 유지 퀘스트를 뒤에서부터 [slots]장만큼 덜어 하루 총량을 맞춘다. */
    private fun trimKeepQuests(context: Context, book: QuestBook, slots: Int) {
        var drop = slots
        val removed = mutableListOf<DailyQuest>()
        for (q in book.quests.filter { isKeepQuest(it) && !it.done }.reversed()) {
            if (drop <= 0) break
            removed.add(q)
            drop--
        }
        if (removed.isEmpty()) return
        val ids = removed.map { it.id }.toSet()
        book.quests = book.quests.filter { it.id !in ids }.toMutableList()
        // 다른 기기와 합칠 때 되살아나지 않도록 덜어 낸 퀘스트를 기록해 둔다.
        val today = TodayTtsStore.todayKey()
        book.dropped = book.dropped.filter { it.startsWith("$today|") }.toMutableList()
        removed.forEach { book.dropped.add("$today|${it.type}|${it.cardId}") }
    }

    /** 오늘 덜어 낸 퀘스트가 합치기로 되살아났다면 다시 뺀다. 이미 푼 것은 그대로 둔다. */
    private fun applyDropped(book: QuestBook, today: String) {
        val tomb = book.dropped.filter { it.startsWith("$today|") }.map { it.removePrefix("$today|") }.toSet()
        book.dropped = book.dropped.filter { it.startsWith("$today|") }.toMutableList()
        if (tomb.isEmpty()) return
        book.quests = book.quests.filter { it.done || (it.type + "|" + it.cardId) !in tomb }.toMutableList()
    }

    fun addExamWeak(context: Context, cards: List<Card>) {
        if (cards.isEmpty()) return
        val book = read(context)
        val have = (book.quests + book.backlog).map { it.cardId }.toMutableSet()
        var added = 0
        pickByChance(context, cards, 4).forEach { card ->
            if (card.id in have) return@forEach
            added++
            book.quests.add(
                if (isSeriousCard(context, card, missCount = 0, selfMiss = 0))
                    bodyQuest(book.date, card, hint = "모의고사 · $HINT_BODY")
                else writeQuest(book.date, card, target = 1, hint = "모의고사")
            )
            have.add(card.id)
            RecallStore.bumpDueNow(context, card.id)
        }
        // 4페이즈는 모의고사로 틀린 개념도 하루 총량에 포함 → 그만큼 인출 유지를 뺀다.
        if (added > 0 && PhaseStore.current(context) == 4) trimKeepQuests(context, book, added)
        write(context, book)
    }

    private fun writeQuest(date: String, card: Card, target: Int, hint: String = ""): DailyQuest =
        DailyQuest(
            id = "w_" + UUID.randomUUID().toString().take(8),
            date = date,
            type = TYPE_WRITE,
            cardId = card.id,
            title = card.topicTitle.ifBlank { card.title },
            subject = canonicalizeSubject(card.subject),
            hint = hint,
            target = target
        )

    private fun bodyQuest(date: String, card: Card, hint: String = HINT_BODY): DailyQuest =
        DailyQuest(
            id = "b_" + UUID.randomUUID().toString().take(8),
            date = date,
            type = TYPE_BODY,
            cardId = card.id,
            title = card.topicTitle.ifBlank { card.title },
            subject = canonicalizeSubject(card.subject),
            hint = hint,
            target = 1
        )

    /** 반복 실패, 재시도도 실패, 목차·문장이 둘 다 막힌 장만 본문 전체 쓰기로 올린다. */
    fun isSeriousCard(
        context: Context,
        card: Card,
        missCount: Int,
        selfMiss: Int
    ): Boolean {
        val lapses = RecallStore.lapses(context, card.id)
        return missCount >= 2 || selfMiss >= 2 || lapses >= 3
    }

    fun rebuildFromSession(
        context: Context,
        results: List<Pair<Card, Int>>,
        selfMissByCard: Map<String, Int> = emptyMap(),
        failKindByCard: Map<String, Int> = emptyMap()
    ) {
        val book = read(context)
        book.date = TodayTtsStore.todayKey()
        book.recallDone = true
        results.forEach { (card, _) ->
            if (!card.id.startsWith("case_") && card.id.isNotBlank() && card.id !in book.gradedIds) {
                book.gradedIds.add(card.id)
            }
        }
        val lastByCard = results
            .groupBy { it.first.id }
            .map { (_, rows) -> rows.last() }
        val missAll = lastByCard.filter { it.second == RecallStore.GRADE_MISS }.map { it.first }
            .distinctBy { it.id }
        val newIds = StudyWeekStore.todayNewIds(context)
        val newCards = lastByCard.map { it.first }
            .distinctBy { it.id }
            .filter { !it.id.startsWith("case_") && it.id in newIds }
        val miss = missAll
        val half = lastByCard.filter { it.second == RecallStore.GRADE_HALF }.map { it.first }
            .distinctBy { it.id }
            .filter { h -> miss.none { it.id == h.id } }
        fun kindOf(card: Card) = failKindByCard[card.id]
            ?: RecallStore.lastFailKind(context, card.id)
        val rankedSerious = missAll.sortedWith(
            compareByDescending<Card> { if (kindOf(it) == RecallStore.FAIL_STRUCTURE) 1 else 0 }
                .thenByDescending { RecallStore.lapses(context, it.id) }
                .thenByDescending { selfMissByCard[it.id] ?: 0 }
                .thenByDescending { results.count { r -> r.first.id == it.id && r.second == RecallStore.GRADE_MISS } }
        ).filter { card ->
            kindOf(card) == RecallStore.FAIL_STRUCTURE || isSeriousCard(
                context,
                card,
                missCount = results.count { it.first.id == card.id && it.second == RecallStore.GRADE_MISS },
                selfMiss = selfMissByCard[card.id] ?: 0
            )
        }
        val lastGradeOf = lastByCard.associate { it.first.id to it.second }
        val sessionIds = lastGradeOf.keys
        val seriousIds = rankedSerious.map { it.id }.toSet()
        val quests = mutableListOf<DailyQuest>()
        rankedSerious.forEach { card ->
            quests.add(bodyQuest(book.date, card, hint = "목차부터 다시 · $HINT_BODY"))
        }
        val newIdSet = newCards.map { it.id }.toSet()
        newCards.forEach { card ->
            if (card.id in seriousIds) return@forEach
            if (lastGradeOf[card.id] == RecallStore.GRADE_GOOD) return@forEach
            quests.add(writeQuest(book.date, card, target = 1, hint = "신규 · ${failHint(kindOf(card))}"))
        }
        miss.forEach { card ->
            if (card.id in seriousIds || card.id in newIdSet) return@forEach
            quests.add(writeQuest(book.date, card, target = 1, hint = failHint(kindOf(card))))
        }
        half.forEach { card ->
            if (card.id in seriousIds || card.id in newIdSet) return@forEach
            quests.add(writeQuest(book.date, card, target = 1, hint = failHint(kindOf(card))))
        }
        val budget = todayQuestBudget(context)
        val keepExam = book.quests.filter { !it.done && it.hint.contains("모의고사") }
        val keepBoost = book.quests.filter { !it.done && isBoostQuest(it) }
        val keepKeep = book.quests.filter { !it.done && isKeepQuest(it) && it.cardId !in sessionIds }
        val keepOpen = book.quests.filter { q ->
            !q.done &&
                q.cardId.isNotBlank() &&
                q.cardId !in sessionIds &&
                !q.hint.contains("모의고사") &&
                !isBoostQuest(q) &&
                !isKeepQuest(q)
        }
        val have = quests.map { it.cardId }.toMutableSet()
        keepExam.forEach { q ->
            if (q.cardId !in have) {
                quests.add(q)
                have.add(q.cardId)
            }
        }
        keepKeep.forEach { q ->
            if (q.cardId !in have) {
                quests.add(q)
                have.add(q.cardId)
            }
        }
        keepBoost.forEach { q ->
            if (q.cardId in have) return@forEach
            val keepNew = q.cardId in newIds || q.hint.contains("신규")
            if (!keepNew && quests.count { !it.done } >= budget) return@forEach
            quests.add(q)
            have.add(q.cardId)
        }
        keepOpen.forEach { q ->
            if (q.cardId in have) return@forEach
            if (quests.count { !it.done } >= budget) return@forEach
            quests.add(q)
            have.add(q.cardId)
        }
        book.quests = quests
        val todayIds = quests.map { it.cardId }.toSet()
        book.backlog.removeAll { it.cardId in todayIds }
        book.retrainIds = (newCards + miss + half + rankedSerious).map { it.id }
            .plus(keepExam.map { it.cardId })
            .plus(keepBoost.map { it.cardId })
            .plus(keepOpen.map { it.cardId })
            .distinct()
            .toMutableList()
        write(context, book)
        addDueCurveQuests(context)
        val listenCards = pickByChance(context, (miss + half).distinctBy { it.id }, listenCap(context))
        if (listenCards.isNotEmpty()) {
            TodayTtsStore.setNextMorningFromIds(
                context,
                listenCards.map { it.id },
                "인출에서 막힌 주제를 다음 출근길에 듣도록 묶어 두었습니다"
            )
        }
    }

    /** 인출의 약 1/3과 오늘 신규 인출 중 큰 값. 신규가 없으면 1/3만. */
    fun todayQuestBudget(context: Context): Int {
        // 3·4페이즈는 신규·1/3 규칙을 쓰지 않는다. 인출 유지 분량 + 사례 복습 몫이 예산이다.
        if (PhaseStore.current(context) >= 3) {
            val caseRoom = maxOf(
                StudyLoadStore.todayCaseCount(context),
                StudyLoadStore.todayExamCaseCap(context),
                2
            )
            return (StudyLoadStore.todayCards(context) + caseRoom).coerceAtLeast(2)
        }
        val n = StudyLoadStore.todayCards(context)
        val third = if (n <= 0) 2 else (n / 3).coerceAtLeast(1)
        return maxOf(third, newQuestFloor(context))
    }

    private fun newQuestFloor(context: Context): Int {
        val want = StudyLoadStore.newPerDay(context)
        val newToday = StudyWeekStore.todayNewIds(context).size
        if (want <= 0) return newToday
        val unseen = unseenConceptCount(context)
        return maxOf(newToday, minOf(want, unseen + newToday))
    }

    private fun unseenConceptCount(context: Context): Int {
        val counts = RecallStore.allRecallCounts(context)
        return CardStore.getAllCards(context).count {
            it.type == "concept" && it.topicTitle.isNotBlank() && (counts[it.id] ?: 0) <= 0
        }
    }

    private fun curveCap(context: Context): Int =
        (todayQuestBudget(context) / 3).coerceAtLeast(0)

    private fun listenCap(context: Context): Int =
        (todayQuestBudget(context) + 1).coerceIn(2, 6)

    private fun chanceRank(context: Context, cardId: String): Int =
        when (ExamChanceStore.get(context, cardId)) {
            ExamChanceStore.HIGH -> 3
            ExamChanceStore.MID -> 2
            ExamChanceStore.LOW -> 0
            else -> 1
        }

    private fun pickByChance(context: Context, cards: List<Card>, cap: Int): List<Card> {
        if (cap <= 0) return emptyList()
        return cards.distinctBy { it.id }
            .sortedWith(
                compareByDescending<Card> { chanceRank(context, it.id) }
                    .thenByDescending { RecallStore.lapses(context, it.id) }
            )
            .take(cap)
    }

    fun todayVolume(json: String): Int {
        if (json.isBlank()) return 0
        val today = TodayTtsStore.todayKey()
        return try {
            val b = gson.fromJson(json, QuestBook::class.java) ?: return 0
            normalize(b)
            val snap = if (b.date == today) todaySnap(b) else b.days[today]
            if (snap == null) return 0
            var n = 0
            if (snap.recallDone) n += 20
            n += snap.gradedIds.distinct().size
            n += snap.quests.sumOf { it.progress.coerceAtLeast(0) }
            n += snap.quests.count { it.done }
            n
        } catch (_: Exception) {
            0
        }
    }

    fun mergeCloudJson(localJson: String, cloudJson: String, sessionOpen: Boolean = false): String {
        val today = TodayTtsStore.todayKey()
        fun parse(json: String): QuestBook {
            if (json.isBlank()) return QuestBook(today)
            return try {
                val b = gson.fromJson(json, QuestBook::class.java) ?: QuestBook(today)
                normalize(b)
                b
            } catch (_: Exception) {
                QuestBook(today)
            }
        }
        val a = parse(localJson)
        val b = parse(cloudJson)
        snapshot(a)
        snapshot(b)
        val days = mutableMapOf<String, QuestDaySnap>()
        (a.days.keys + b.days.keys).forEach { k ->
            days[k] = mergeDay(a.days[k], b.days[k])
        }
        val graded = linkedSetOf<String>()
        val quests = linkedMapOf<String, DailyQuest>()
        val tomb = (a.dropped + b.dropped)
            .filter { it.startsWith("$today|") }
            .map { it.removePrefix("$today|") }
            .toSet()
        fun takeQuest(q: DailyQuest) {
            if (staleDoneQuest(q, today)) return
            if (!q.done && (q.type + "|" + q.cardId) in tomb) return
            val key = q.type + "|" + q.cardId
            val old = quests[key]
            quests[key] = if (old == null) q.copy() else pickQuest(old, q, preferFresh = true)
        }
        fun todayQuestsOf(book: QuestBook): List<DailyQuest> {
            val out = mutableListOf<DailyQuest>()
            if (TodayTtsStore.canonKey(book.date) == today) out.addAll(book.quests)
            book.days[today]?.quests?.let { out.addAll(it) }
            return out
        }
        fun todayGradedOf(book: QuestBook): Set<String> {
            val out = linkedSetOf<String>()
            if (TodayTtsStore.canonKey(book.date) == today) out.addAll(book.gradedIds)
            book.days[today]?.gradedIds?.let { out.addAll(it) }
            return out
        }
        fun todayDoneOf(book: QuestBook): Boolean {
            if (TodayTtsStore.canonKey(book.date) == today && book.recallDone) return true
            return book.days[today]?.recallDone == true
        }
        val gradedA = todayGradedOf(a)
        val gradedB = todayGradedOf(b)
        graded.addAll(gradedA)
        graded.addAll(gradedB)
        todayQuestsOf(a).forEach(::takeQuest)
        todayQuestsOf(b).forEach(::takeQuest)
        val recallDone = if (sessionOpen) false else todayDoneOf(a) || todayDoneOf(b)
        days[today] = QuestDaySnap(
            date = today,
            recallDone = recallDone,
            quests = quests.values.map { it.copy() }.toMutableList(),
            gradedIds = graded.toMutableList()
        )
        val backlog = compactBacklog(a.backlog + b.backlog)
        return gson.toJson(
            QuestBook(
                date = today,
                gradedIds = graded.toMutableList(),
                quests = quests.values.toMutableList(),
                recallDone = recallDone,
                days = days,
                backlog = backlog.toMutableList(),
                retrainIds = (a.retrainIds + b.retrainIds).distinct().toMutableList(),
                dropped = tomb.map { "$today|$it" }.toMutableList()
            )
        )
    }

    private fun mergeDay(da: QuestDaySnap?, db: QuestDaySnap?): QuestDaySnap {
        if (da == null) return db!!
        if (db == null) return da
        val quests = linkedMapOf<String, DailyQuest>()
        val live = da.date == TodayTtsStore.todayKey() || db.date == TodayTtsStore.todayKey()
        (da.quests + db.quests).forEach { q ->
            val key = q.type + "|" + q.cardId
            val old = quests[key]
            quests[key] = if (old == null) q.copy() else pickQuest(old, q, preferFresh = live)
        }
        return QuestDaySnap(
            date = da.date.ifBlank { db.date },
            recallDone = da.recallDone || db.recallDone,
            quests = quests.values.map { it.copy() }.toMutableList(),
            gradedIds = (da.gradedIds + db.gradedIds).distinct().toMutableList()
        )
    }
}
