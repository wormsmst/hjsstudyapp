package com.example.adminmemo

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class RecallActivity : BaseActivity() {

    override val showGeminiFab = true

    override fun geminiStudyContext(): String {
        val card = queue.getOrNull(index) ?: return ""
        return "${card.topicTitle}\n${card.back}"
    }

    private var queue: List<Card> = emptyList()
    private var index = 0
    private var revealed = false
    private var bodyOpen = false
    private var items: List<RecallCheckItem> = emptyList()
    private var keyStates = intArrayOf()
    private val checkRows = mutableListOf<Pair<RadioGroup, Int>>()
    private var cascadingNo = false
    private var remainSec = THINK_SEC
    private var caseMode = false
    private var fromCards = false
    private var bodyWriteForced = false
    private var retrainMode = false
    private var boostMode = false
    private var unseenMode = false
    private var sessionSubject = ALL_SUBJECTS_KEY
    private var sessionPeriod = 0
    private var resumedSession = false
    private var sessionStarted = false
    private var originalForcedIds: List<String> = emptyList()
    private var baseCount = 0
    private var caseStage = 0
    private var pendingGrade: Int? = null
    private var pendingFailKind = RecallStore.FAIL_NONE
    private var missLoop = false
    private var missQueue: List<RecallCheckItem> = emptyList()
    private var missIndex = 0
    private var missPeekOpen = false
    private var peekLockUntil = 0L
    private val results = mutableListOf<Pair<Card, Int>>()
    private val pendingFlush = mutableListOf<PendingGrade>()
    private val selfMissByCard = mutableMapOf<String, Int>()
    private val failKindByCard = mutableMapOf<String, Int>()
    private val retried = mutableSetOf<String>()
    private val pendingRetry = mutableListOf<Card>()
    private val achieveHits = mutableListOf<AchieveHit>()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (revealed || isFinishing) return
            remainSec--
            bindTimer()
            if (remainSec <= 0) {
                val hint = findViewById<TextView>(R.id.tvRecallHint)
                hint.visibility = View.VISIBLE
                hint.text =
                    "생각 시간이 지났어요. 쓰기를 마친 뒤 항목을 고르면 됩니다. 채점은 고른 항목만 봅니다."
                return
            }
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val subject = intent.getStringExtra(EXTRA_SUBJECT) ?: ALL_SUBJECTS_KEY
        val period = intent.getIntExtra(EXTRA_RECALL_PERIOD, 0)
        caseMode = intent.getBooleanExtra(EXTRA_RECALL_CASE, false)
        val unseen = intent.getBooleanExtra(EXTRA_RECALL_UNSEEN, false)
        val forcedIds = intent.getStringArrayListExtra(EXTRA_RECALL_CARD_IDS).orEmpty()
        fromCards = forcedIds.isNotEmpty()
        bodyWriteForced = intent.getBooleanExtra(EXTRA_RECALL_BODY, false)
        retrainMode = intent.getBooleanExtra(EXTRA_RECALL_RETRAIN, false)
        boostMode = intent.getBooleanExtra(EXTRA_RECALL_BOOST, false)
        unseenMode = unseen
        sessionSubject = subject
        sessionPeriod = period
        originalForcedIds = forcedIds
        fun begin() {
            if (sessionStarted) return
            sessionStarted = true
            val side = sideSession()
            val snap = RecallSessionStore.load(this, side)
            val todayOpen = snap != null &&
                RecallSessionStore.unfinished(snap) &&
                RecallSessionStore.isToday(snap)
            when {
                todayOpen &&
                    RecallSessionStore.matches(
                        snap, subject, period, caseMode, unseen, bodyWriteForced, retrainMode, originalForcedIds
                    ) -> startResumed(snap)
                todayOpen && !side -> askResumeOrFresh(snap)
                else -> startFresh(clearSnap = true)
            }
        }
        if (FirebaseSyncManager.isSignedIn()) {
            FirebaseSyncManager.syncProgressNow(this) { _, _ ->
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    begin()
                }
            }
        } else {
            begin()
        }
    }

    private fun askResumeOrFresh(snap: RecallSessionSnap) {
        AlertDialog.Builder(this)
            .setTitle("남은 인출이 있어요")
            .setMessage(
                "${RecallSessionStore.scopeLabel(snap)}\n\n" +
                    "이어서 풀면 남은 큐를 계속 풉니다. 오늘 새로 시작하면 남은 큐만 버리고, 이미 채점한 장은 그대로 둡니다."
            )
            .setPositiveButton("이어서 풀기") { _, _ -> startResumed(snap) }
            .setNegativeButton("오늘 새로 시작") { _, _ -> startFresh(clearSnap = true) }
            .setNeutralButton("돌아가기") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun startResumed(snap: RecallSessionSnap) {
        sessionSubject = snap.subject
        sessionPeriod = snap.period
        caseMode = snap.caseMode
        unseenMode = snap.unseen
        bodyWriteForced = snap.bodyWrite
        retrainMode = snap.retrain
        originalForcedIds = snap.forcedIds
        fromCards = snap.forcedIds.isNotEmpty()
        queue = restoreSession(snap)
        resumedSession = queue.isNotEmpty()
        if (queue.isEmpty()) startFresh(clearSnap = true) else afterQueueReady()
    }

    private fun sideSession(): Boolean =
        fromCards || retrainMode || bodyWriteForced || boostMode

    private fun startFresh(clearSnap: Boolean) {
        if (clearSnap) RecallSessionStore.clear(this, sideSession())
        resumedSession = false
        val forcedIds = originalForcedIds
        queue = when {
            forcedIds.isNotEmpty() -> {
                val byId = CardStore.getAllCards(this).associateBy { it.id }
                forcedIds.mapNotNull { byId[it] }
                    .ifEmpty { RecallStore.pickQueue(this, sessionSubject, sessionPeriod) }
            }
            caseMode -> MockExamRepository.pickCaseQueue(
                this,
                sessionSubject,
                sessionPeriod,
                if (RecallStore.isWeekend()) 6 else 4
            )
            else -> RecallStore.pickQueue(this, sessionSubject, sessionPeriod, unseenOnly = unseenMode)
        }
        afterQueueReady()
    }

    private fun afterQueueReady() {
        if (queue.isEmpty()) {
            Toast.makeText(
                this,
                if (unseenMode) "이번 달에 아직 인출하지 않은 주제가 없어요" else "인출할 주제가 없어요",
                Toast.LENGTH_SHORT
            ).show()
            finish()
            return
        }
        if (baseCount <= 0) baseCount = queue.size
        if (shouldWarmup()) {
            showWarmup()
            return
        }
        bindSessionUi()
        if (resumedSession && index > 0) {
            Toast.makeText(this, "${index + 1}번부터 이어서 풉니다", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shouldWarmup(): Boolean {
        if (resumedSession || fromCards || retrainMode || caseMode || boostMode) return false
        return queue.isNotEmpty()
    }

    private fun showWarmup() {
        setContentView(R.layout.activity_recall_warmup)
        val d = resources.displayMetrics.density
        val seen = StudyWeekStore.everRecalledIds(this)
        val spoken = RecallStore.warmupCards(this)
        val spokenBox = findViewById<LinearLayout>(R.id.layoutWarmupCards)
        spokenBox.removeAllViews()
        val showSpoken = spoken.isNotEmpty()
        findViewById<View>(R.id.cardWarmupSpoken).visibility = if (showSpoken) View.VISIBLE else View.GONE
        spoken.forEachIndexed { i, card ->
            spokenBox.addView(warmupLine(i, card, seen, d, spoken = true))
        }
        findViewById<TextView>(R.id.tvTodayRecallTitle).text = "오늘 인출 ${queue.size}장"
        val fresh = queue.count { card ->
            RecallStore.seenAgoLabel(this, card.id, card.id in seen) == "신규"
        }
        val review = queue.size - fresh
        findViewById<TextView>(R.id.tvTodayRecallSummary).text = when {
            fresh == 0 -> "복습 ${review}장"
            review == 0 -> "신규 ${fresh}장"
            else -> "신규 $fresh · 복습 $review"
        }
        bindTodayRecallColumns()
        findViewById<View>(R.id.btnWarmupStart).setOnClickListener { bindSessionUi() }
    }

    private fun warmupLine(
        index: Int,
        card: Card,
        seen: Set<String>,
        d: Float,
        spoken: Boolean
    ): View {
        val title = card.topicTitle.ifBlank { card.title }
        val whenLabel = if (spoken) {
            RecallStore.weakAgoLabel(this, card.id).ifBlank {
                RecallStore.seenAgoLabel(this, card.id, card.id in seen)
            }
        } else {
            RecallStore.seenAgoLabel(this, card.id, card.id in seen)
        }
        val main = ContextCompat.getColor(this, R.color.text_main)
        val sub = ContextCompat.getColor(this, R.color.text_sub)
        val accent = ContextCompat.getColor(this, R.color.accent)
        val fresh = whenLabel == "신규"
        val padV = ((if (spoken) 10 else 8) * d).toInt()
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, padV, 0, padV)
        val num = TextView(this)
        num.text = "${index + 1}"
        num.textSize = if (spoken) 16f else 13f
        num.setTextColor(sub)
        num.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        num.minWidth = (22 * d).toInt()
        row.addView(num, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val gap = (10 * d).toInt()
        val subjectTv = TextView(this)
        subjectTv.text = canonicalizeSubject(card.subject)
        subjectTv.textSize = 12f
        subjectTv.setTextColor(ContextCompat.getColor(this, R.color.primary))
        subjectTv.maxLines = 1
        subjectTv.ellipsize = android.text.TextUtils.TruncateAt.END
        subjectTv.gravity = Gravity.CENTER_VERTICAL
        subjectTv.minWidth = (72 * d).toInt()
        row.addView(subjectTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = gap
        })
        val titleTv = TextView(this)
        titleTv.text = title
        titleTv.textSize = if (spoken) 17f else 15f
        titleTv.setTypeface(titleTv.typeface, Typeface.BOLD)
        titleTv.setTextColor(main)
        titleTv.maxLines = if (spoken) 3 else 2
        titleTv.ellipsize = android.text.TextUtils.TruncateAt.END
        titleTv.gravity = Gravity.CENTER_VERTICAL
        row.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = gap
        })
        val badge = TextView(this)
        badge.text = whenLabel
        badge.textSize = 12f
        badge.setTypeface(badge.typeface, Typeface.BOLD)
        badge.setTextColor(if (fresh) accent else sub)
        badge.gravity = Gravity.CENTER
        val chip = GradientDrawable()
        chip.cornerRadius = 10 * d
        chip.setColor(if (fresh) Color.argb(36, Color.red(accent), Color.green(accent), Color.blue(accent))
            else Color.argb(28, Color.red(sub), Color.green(sub), Color.blue(sub)))
        badge.background = chip
        val chipPadH = (8 * d).toInt()
        val chipPadV = (3 * d).toInt()
        badge.setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
        row.addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = gap
        })
        return row
    }

    private fun bindTodayRecallColumns() {
        val box = findViewById<LinearLayout>(R.id.layoutTodayRecall) ?: return
        box.removeAllViews()
        val d = resources.displayMetrics.density
        val seen = StudyWeekStore.everRecalledIds(this)
        val land = isLandscape()
        if (!land) {
            box.orientation = LinearLayout.VERTICAL
            queue.forEachIndexed { i, card ->
                box.addView(warmupLine(i, card, seen, d, spoken = false))
            }
            return
        }
        box.orientation = LinearLayout.HORIZONTAL
        val gap = (96 * d).toInt()
        fun column(): LinearLayout {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            return col
        }
        val left = column()
        val right = column()
        (right.layoutParams as LinearLayout.LayoutParams).marginStart = gap
        val mid = (queue.size + 1) / 2
        queue.forEachIndexed { i, card ->
            val line = warmupLine(i, card, seen, d, spoken = false)
            if (i < mid) left.addView(line) else right.addView(line)
        }
        box.addView(left)
        box.addView(right)
    }

    private fun bindSessionUi() {
        setContentView(R.layout.activity_recall)
        bindRecallSplit()
        confirmLeaveOnBack("인출을 그만둘까요? 푼 장은 저장되어 다음에 이어서 풀 수 있어요.") {
            index < queue.size && results.size < queue.size
        }
        wireRecallGeminiBody()
        findViewById<View>(R.id.btnRecallReveal).setOnClickListener {
            if (!missLoop) reveal()
        }
        findViewById<View>(R.id.btnRecallReveal).setOnTouchListener { v, ev ->
            if (!missLoop) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (peekLocked()) {
                        v.isPressed = false
                        true
                    } else {
                        missPeekOpen = true
                        bindMissPeek()
                        v.isPressed = true
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasOpen = missPeekOpen
                    missPeekOpen = false
                    bindMissPeek()
                    v.isPressed = false
                    if (wasOpen) armPeekLock()
                    true
                }
                else -> true
            }
        }
        findViewById<View>(R.id.btnRecallBody).setOnClickListener {
            when {
                missLoop && missIndex >= missQueue.size - 1 -> toggleBody()
                missLoop -> confirmSkipMissLoop()
                else -> toggleBody()
            }
        }
        findViewById<View>(R.id.btnRecallConfirm).setOnClickListener {
            if (missLoop) {
                advanceMissLoop()
                return@setOnClickListener
            }
            val g = computedGrade()
            if (g == null) {
                Toast.makeText(this, "모든 항목을 고르세요", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (g == RecallStore.GRADE_GOOD) continueAfterGrade(g, RecallStore.FAIL_NONE)
            else showFailKind(g)
        }
        findViewById<View>(R.id.btnFailStructure).setOnClickListener {
            continueAfterGrade(pendingGrade ?: return@setOnClickListener, RecallStore.FAIL_STRUCTURE)
        }
        findViewById<View>(R.id.btnFailTip).setOnClickListener {
            continueAfterGrade(pendingGrade ?: return@setOnClickListener, RecallStore.FAIL_TIP)
        }
        showCard()
        if (!isFinishing && queue.isNotEmpty() && index < queue.size && !sideSession()) {
            flushCheckpoint()
        }
    }

    override fun onResume() {
        super.onResume()
        if (findViewById<View?>(R.id.layoutRecallSplit) != null && !revealed) {
            refreshQueueFromStore()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (findViewById<View?>(R.id.layoutRecallSplit) != null) {
            bindRecallSplit()
            orderMissActions(missMode = missLoop)
            if (missLoop) paintPeekButton()
        }
        if (findViewById<View?>(R.id.layoutTodayRecall) != null) bindTodayRecallColumns()
        if (findViewById<View?>(R.id.btnRecallHome) != null) bindResultActionButtons()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        handler.removeCallbacks(peekLockTick)
        StudyTimerPulse.stop(findViewById(R.id.tvRecallTimer))
        super.onDestroy()
    }

    private fun bindConfuseHint(card: Card, focusHeading: String? = null) {
        val tv = findViewById<TextView>(R.id.tvRecallConfuse)
        val line = if (caseMode) "" else SimilarTopics.confuseLine(this, card, focusHeading)
        tv.text = line
        tv.visibility = if (line.isBlank()) View.GONE else View.VISIBLE
    }

    private fun showCard() {
        handler.removeCallbacks(tick)
        if (index >= queue.size) {
            if (pendingRetry.isNotEmpty()) {
                retried.addAll(pendingRetry.map { it.id })
                queue = queue + pendingRetry.toList()
                pendingRetry.clear()
                flushCheckpoint()
            } else {
                showResult()
                return
            }
        }
        revealed = false
        bodyOpen = false
        caseStage = 0
        missLoop = false
        missQueue = emptyList()
        missIndex = 0
        missPeekOpen = false
        pendingFailKind = RecallStore.FAIL_NONE
        orderMissActions(missMode = false)
        items = emptyList()
        keyStates = intArrayOf()
        refreshQueueFromStore()
        val card = queue[index]
        val bodyWrite = isBodyWrite(card)
        remainSec = thinkSecondsFor(card, bodyWrite)
        val modeLabel = when {
            retrainMode -> "다시 인출"
            boostMode -> "보강 인출"
            caseMode -> "사례 인출"
            bodyWrite -> "본문 전체 쓰기"
            fromCards -> "퀘스트 인출"
            else -> "인출"
        }
        findViewById<TextView>(R.id.tvRecallProgress).text =
            "$modeLabel  ${recallProgressLabel()}"
        findViewById<TextView>(R.id.tvRecallSubject).text = canonicalizeSubject(card.subject)
        findViewById<TextView>(R.id.tvRecallTitle).text = if (caseMode) {
            card.front.ifBlank { "${card.topicTitle}  사례" }
        } else {
            card.topicTitle.ifBlank { card.title }
        }
        bindConfuseHint(card)
        val hint = findViewById<TextView>(R.id.tvRecallHint)
        hint.text = when {
            caseMode ->
                "① 결론 한 문장 ② 이유 한 문장 ③ 목차 순으로 쓰세요. ${remainSec}초."
            bodyWrite ->
                "제목만 보고 목차와 본문을 처음부터 끝까지 문장으로 쓰세요. 막힌 항목만 골라 쓰지 마세요. ${remainSec}초."
            else -> ""
        }
        hint.visibility = if (hint.text.isBlank()) View.GONE else View.VISIBLE
        findViewById<LinearLayout>(R.id.layoutRecallRubric).visibility = View.GONE
        findViewById<View>(R.id.btnRecallReveal).visibility = View.VISIBLE
        findViewById<MaterialButton>(R.id.btnRecallReveal).text =
            when {
                caseMode -> "결론 채점"
                bodyWrite -> "쓴 뒤 대조하기"
                else -> "목차 대조하기"
            }
        findViewById<View>(R.id.btnRecallBody).visibility = View.GONE
        findViewById<View>(R.id.btnRecallConfirm).visibility = View.GONE
        findViewById<View>(R.id.layoutRecallMissNav).visibility = View.GONE
        findViewById<View>(R.id.layoutRecallFailKind).visibility = View.GONE
        pendingGrade = null
        findViewById<LinearLayout>(R.id.layoutRecallChecks).removeAllViews()
        checkRows.clear()
        bindBodyOpen(false)
        findViewById<TextView>(R.id.tvRecallGradeHint).text = ""
        findViewById<View>(R.id.tvRecallGradeHint).visibility = View.GONE
        bindRecallActionPad(false)
        bindTimer()
        bindCoach()
        handler.postDelayed(tick, 1000L)
    }

    private fun bindTimer() {
        val tv = findViewById<TextView>(R.id.tvRecallTimer)
        if (revealed && (!caseMode || caseStage >= 3)) {
            StudyTimerPulse.stop(tv)
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_tile))
            tv.text = "대조 중"
            return
        }
        val m = remainSec / 60
        val s = remainSec % 60
        tv.text = if (remainSec <= 0) "시간 종료" else String.format("%d:%02d", m, s)
        StudyTimerPulse.bind(
            tv,
            remainSec,
            counting = remainSec > 0,
            idleColorRes = R.color.text_on_tile
        )
    }

    private fun reveal() {
        refreshQueueFromStore()
        val card = queue.getOrNull(index) ?: return
        if (caseMode && caseStage < 3) {
            handler.removeCallbacks(tick)
            caseStage++
            val chunk = caseRecallItemChunks(card).getOrNull(caseStage - 1).orEmpty()
            appendChecks(chunk)
            findViewById<LinearLayout>(R.id.layoutRecallRubric).visibility = View.VISIBLE
            findViewById<TextView>(R.id.tvRecallHint).text = when (caseStage) {
                1 -> "결론이 있었는지 고르세요. 이어서 이유를 쓰세요."
                2 -> "이유의 핵심을 고른 뒤, 목차를 쓰세요."
                else -> "이 목차가 있었는지 고르세요. 본문은 채점 뒤에 펼치세요."
            }
            findViewById<MaterialButton>(R.id.btnRecallReveal).text = when (caseStage) {
                1 -> "이유 채점"
                2 -> "목차 대조하기"
                else -> "목차 대조하기"
            }
            if (caseStage >= 3) finishReveal(card)
            bindCoach()
            return
        }
        handler.removeCallbacks(tick)
        findViewById<LinearLayout>(R.id.layoutRecallChecks).removeAllViews()
        checkRows.clear()
        appendChecks(outlineRecallItems(card))
        finishReveal(card)
    }

    private fun finishReveal(card: Card) {
        revealed = true
        bindTimer()
        findViewById<LinearLayout>(R.id.layoutRecallRubric).visibility = View.VISIBLE
        findViewById<View>(R.id.btnRecallReveal).visibility = View.GONE
        findViewById<View>(R.id.btnRecallBody).visibility = View.VISIBLE
        findViewById<View>(R.id.btnRecallConfirm).visibility = View.VISIBLE
        findViewById<View>(R.id.layoutRecallMissNav).visibility = View.VISIBLE
        findViewById<View>(R.id.layoutRecallFailKind).visibility = View.GONE
        pendingGrade = null
        findViewById<TextView>(R.id.tvRecallBody).text = recallBodyText()
        wireRecallGeminiBody()
        bindBodyOpen(false)
        bindGradeHint()
        bindCoach()
    }

    private fun appendChecks(chunk: List<RecallCheckItem>) {
        val startKeys = keyStates.size
        items = items + chunk
        val newKeys = chunk.size
        keyStates = IntArray(startKeys + newKeys) { i ->
            if (i < startKeys && i < keyStates.size) keyStates[i] else MARK_YES
        }
        val box = findViewById<LinearLayout>(R.id.layoutRecallChecks)
        val d = resources.displayMetrics.density
        var keyIndex = startKeys
        chunk.forEach { item ->
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            val tv = TextView(this)
            tv.text = item.heading
            tv.textSize = 15f
            tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_main))
            tv.setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (2 * d).toInt())
            col.addView(tv)
            val i = keyIndex
            keyIndex++
            val group = RadioGroup(this)
            group.orientation = LinearLayout.HORIZONTAL
            group.gravity = Gravity.CENTER_VERTICAL
            group.setPadding((4 * d).toInt(), 0, (4 * d).toInt(), (6 * d).toInt())
            group.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            fun mark(label: String, visible: Boolean = true): RadioButton {
                val b = RadioButton(this)
                b.id = View.generateViewId()
                b.text = label
                b.textSize = 13f
                b.minWidth = 0
                b.maxLines = 1
                b.setSingleLine(true)
                b.layoutParams = RadioGroup.LayoutParams(
                    RadioGroup.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                b.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                b.isEnabled = visible
                b.isClickable = visible
                group.addView(b)
                return b
            }
            val yes = mark("있음")
            val no = mark("없음")
            val gapBtn = mark("세부내용빠짐", item.allowGap)
            val gapId = if (item.allowGap) gapBtn.id else -1
            group.setOnCheckedChangeListener { _, checkedId ->
                keyStates[i] = when (checkedId) {
                    yes.id -> MARK_YES
                    no.id -> MARK_NO
                    gapId -> MARK_GAP
                    else -> MARK_NONE
                }
                if (!cascadingNo && keyStates[i] == MARK_NO) {
                    cascadingNo = true
                    val desc = items.getOrNull(i)?.descendantCount ?: 0
                    for (j in 1..desc) {
                        val idx = i + j
                        if (idx >= checkRows.size) break
                        keyStates[idx] = MARK_NO
                        val (childGroup, childNoId) = checkRows[idx]
                        if (childGroup.checkedRadioButtonId != childNoId) {
                            childGroup.check(childNoId)
                        }
                    }
                    cascadingNo = false
                }
                bindGradeHint()
            }
            checkRows.add(group to no.id)
            yes.isChecked = true
            col.addView(group)
            val hint = item.keys.firstOrNull().orEmpty().trim()
            val title = outlineHeadingText(item.heading)
            if (item.allowGap && hint.isNotBlank() && hint != title) {
                val hintTv = TextView(this)
                hintTv.text = "힌트  $hint"
                hintTv.textSize = 13f
                hintTv.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
                hintTv.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), (4 * d).toInt())
                col.addView(hintTv)
            }
            val cv = CardView(this)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (8 * d).toInt()
            cv.layoutParams = lp
            cv.radius = 12 * d
            cv.cardElevation = 1 * d
            cv.setCardBackgroundColor(ContextCompat.getColor(this, R.color.recall_tile))
            cv.addView(col)
            box.addView(cv)
        }
        bindGradeHint()
    }

    private fun recallBodyText(): CharSequence {
        val card = queue.getOrNull(index) ?: return ""
        val raw = if (caseMode) caseAnswerBody(card) else card.back
        return styledStudyAnswer(this, raw, CardStore.isLocallyEdited(this, card.id))
    }

    /** 사례 해답을 펼칠 때만 테마 이름을 붙인다. */
    private fun caseAnswerBody(card: Card): String {
        val id = card.id.removePrefix("case_")
        val themes = if (card.id.startsWith("case_")) {
            MockExamStore.getAll(this).firstOrNull { it.id == id }?.themeList().orEmpty()
        } else {
            emptyList()
        }
        if (themes.isEmpty()) return card.back
        return "테마  ${themes.joinToString(" · ")}\n\n${card.back.trim()}"
    }

    private fun bindBodyOpen(open: Boolean) {
        val justOpened = open && !bodyOpen
        bodyOpen = open
        val land = isLandscape()
        val left = findViewById<TextView?>(R.id.tvRecallBodyLeft)
        val right = findViewById<TextView>(R.id.tvRecallBody)
        val src = recallBodyText()
        if (bodyOpen) {
            if (land && left != null) {
                left.text = src
                showRecallBodyPane(left = true, animate = justOpened)
            } else {
                right.text = src
                showRecallBodyPane(left = false, animate = justOpened)
            }
        } else {
            hideRecallBodyPanes()
        }
        findViewById<MaterialButton>(R.id.btnRecallBody).text = when {
            missLoop && missIndex >= missQueue.size - 1 ->
                if (bodyOpen) "본문 접기" else "본문내용 보기"
            missLoop -> "남은 빈칸 건너뛰기"
            bodyOpen -> "본문 접기"
            else -> "본문 보기"
        }
        if (bodyOpen) wireRecallGeminiBody()
        bindCoach()
        applyPortraitBodyGaps()
    }

    private fun showRecallBodyPane(left: Boolean, animate: Boolean) {
        val leftPane = findViewById<View?>(R.id.layoutRecallBodyLeftPane)
        val rightPane = findViewById<View>(R.id.layoutRecallBodyPane)
        val pane = if (left) leftPane else rightPane
        val other = if (left) rightPane else leftPane
        other?.animate()?.cancel()
        other?.visibility = View.GONE
        if (pane == null) return
        pane.animate().cancel()
        pane.visibility = View.VISIBLE
        if (animate) {
            pane.alpha = 0.15f
            pane.post {
                val gap = (12 * resources.displayMetrics.density).toInt()
                val scroll = findViewById<ScrollView>(
                    if (left) R.id.svRecallLeft else R.id.svRecallRight
                )
                scroll.smoothScrollTo(0, (pane.top - gap).coerceAtLeast(0))
                pane.animate().alpha(1f).setDuration(280).start()
            }
        } else {
            pane.alpha = 1f
        }
    }

    private fun hideRecallBodyPanes() {
        listOfNotNull(
            findViewById<View?>(R.id.layoutRecallBodyLeftPane),
            findViewById<View?>(R.id.layoutRecallBodyPane)
        ).forEach { pane ->
            pane.animate().cancel()
            pane.alpha = 1f
            pane.visibility = View.GONE
        }
    }

    private fun wireRecallGeminiBody() {
        val ctx = { geminiStudyContext() }
        listOfNotNull(
            findViewById<TextView?>(R.id.tvRecallBody),
            findViewById<TextView?>(R.id.tvRecallBodyLeft)
        ).forEach { tv ->
            tv.setTextIsSelectable(true)
            enableGeminiSelection(this, tv, ctx)
        }
    }

    private fun toggleBody() {
        bindBodyOpen(!bodyOpen)
    }

    private fun thinkSecondsFor(card: Card, bodyWrite: Boolean): Int {
        val letters = card.back.count { !it.isWhitespace() }
        fun walk(nodes: List<OutlineNode>): Int =
            nodes.sumOf { n -> if (n.level >= 0) 1 + walk(n.children) else walk(n.children) }
        val heads = walk(parseOutline(card.back))
        val base: Int
        val cap: Int
        val charOver: Int
        val charStep: Int
        val charBonus: Int
        val headOver: Int
        val headBonus: Int
        when {
            caseMode -> {
                base = CASE_THINK_SEC; cap = 360
                charOver = 450; charStep = 220; charBonus = 18
                headOver = 6; headBonus = 8
            }
            bodyWrite -> {
                base = BODY_THINK_SEC; cap = 540
                charOver = 450; charStep = 160; charBonus = 25
                headOver = 5; headBonus = 12
            }
            else -> {
                base = THINK_SEC; cap = 240
                charOver = 450; charStep = 200; charBonus = 15
                headOver = 5; headBonus = 8
            }
        }
        val extraChars = ((letters - charOver).coerceAtLeast(0) / charStep) * charBonus
        val extraHeads = (heads - headOver).coerceAtLeast(0) * headBonus
        return (base + extraChars + extraHeads).coerceIn(base, cap)
    }

    private fun isBodyWrite(card: Card): Boolean {
        if (caseMode) return false
        if (bodyWriteForced) return true
        return DailyQuestStore.questForCard(this, card.id, DailyQuestStore.TYPE_BODY) != null
    }

    private fun bindCoach() {
        val card = queue.getOrNull(index)
        val text = when {
            missLoop -> CoachHints.MISS_PEEK
            card != null && isBodyWrite(card) -> CoachHints.BODY_FULL
            bodyOpen -> CoachHints.BODY
            caseMode && caseStage in 1..2 -> CoachHints.CASE_MID
            caseMode && !revealed -> CoachHints.CASE_THINK
            revealed -> CoachHints.REVEAL
            caseMode -> CoachHints.CASE_THINK
            else -> CoachHints.THINK
        }
        val tv = findViewById<TextView>(R.id.tvRecallCoach)
        if (text.isBlank() || (isPhonePortrait() && bodyOpen)) {
            tv.visibility = View.GONE
        } else {
            tv.visibility = View.VISIBLE
            tv.text = text
        }
    }

    private fun selfMissCount(): Int {
        val n = keyStates.size
        if (n == 0) return 0
        val miss = keyStates.count { it == MARK_NO || it == MARK_GAP }
        return when {
            miss * 2 >= n -> 2
            miss > 0 -> 1
            else -> 0
        }
    }

    private fun computedGrade(): Int? {
        if (keyStates.isEmpty()) return RecallStore.GRADE_HALF
        if (keyStates.any { it == MARK_NONE }) return null
        val n = keyStates.size
        val yes = keyStates.count { it == MARK_YES }
        return when {
            yes * 100 / n >= 70 -> RecallStore.GRADE_GOOD
            yes * 100 / n >= 35 -> RecallStore.GRADE_HALF
            else -> RecallStore.GRADE_MISS
        }
    }

    private fun gradeLabel(g: Int): String = when (g) {
        RecallStore.GRADE_GOOD -> "잘 떠올림"
        RecallStore.GRADE_HALF -> "반쯤"
        else -> "거의 못함"
    }

    private fun bindGradeHint() {
        val btn = findViewById<MaterialButton>(R.id.btnRecallConfirm)
        val n = keyStates.size
        val yes = keyStates.count { it == MARK_YES }
        val no = keyStates.count { it == MARK_NO }
        val gap = keyStates.count { it == MARK_GAP }
        val unset = keyStates.count { it == MARK_NONE }
        val g = computedGrade()
        val parts = mutableListOf<String>()
        if (n > 0) parts.add("있음 $yes  ·  없음 $no  ·  세부내용빠짐 $gap / $n")
        if (unset > 0) parts.add("남은 항목 ${unset}개")
        if (remainSec <= 0) parts.add("시간 종료 · 채점은 항목만")
        if (g != null) parts.add("확정 등급 「${gradeLabel(g)}」")
        val hint = findViewById<TextView>(R.id.tvRecallGradeHint)
        hint.text = parts.joinToString("  ·  ")
        hint.visibility = if (parts.isEmpty()) View.GONE else View.VISIBLE
        bindRecallActionPad(hint.visibility == View.VISIBLE)
        btn.isEnabled = g != null
        btn.text = if (g == null) "항목을 모두 고르세요" else "채점 확정  ·  ${gradeLabel(g)}"
    }

    private fun bindRecallActionPad(hintVisible: Boolean) {
        val bar = findViewById<LinearLayout>(R.id.layoutRecallActions) ?: return
        val d = resources.displayMetrics.density
        val tight = isPhonePortrait() && bodyOpen
        val side = ((if (tight) 12 else 16) * d).toInt()
        val top = when {
            tight || hintVisible -> (4 * d).toInt()
            else -> side
        }
        val bottom = ((if (tight) 8 else 16) * d).toInt()
        bar.setPadding(side, top, side, bottom)
    }

    private fun isPhonePortrait(): Boolean =
        !isLandscape() && resources.configuration.smallestScreenWidthDp < 600

    private fun applyPortraitBodyGaps() {
        val leftSv = findViewById<ScrollView?>(R.id.svRecallLeft) ?: return
        val rightSv = findViewById<ScrollView>(R.id.svRecallRight)
        val bodyPane = findViewById<View>(R.id.layoutRecallBodyPane)
        val d = resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        val tight = isPhonePortrait() && bodyOpen
        if (tight) {
            leftSv.setPadding(dp(16), dp(8), dp(16), dp(2))
            rightSv.setPadding(dp(16), dp(2), dp(16), dp(4))
            val lp = bodyPane.layoutParams as LinearLayout.LayoutParams
            val rubricOn = findViewById<View>(R.id.layoutRecallRubric).visibility == View.VISIBLE
            lp.topMargin = if (rubricOn) dp(6) else 0
            bodyPane.layoutParams = lp
            bodyPane.setPadding(dp(10), dp(8), dp(10), dp(8))
        } else {
            leftSv.setPadding(dp(16), dp(16), dp(16), dp(16))
            rightSv.setPadding(dp(16), dp(16), dp(16), dp(16))
            val lp = bodyPane.layoutParams as LinearLayout.LayoutParams
            lp.topMargin = dp(12)
            bodyPane.layoutParams = lp
            bodyPane.setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val hintOn = findViewById<View>(R.id.tvRecallGradeHint).visibility == View.VISIBLE
        bindRecallActionPad(hintOn)
    }

    private fun bindRecallSplit() {
        val split = findViewById<LinearLayout>(R.id.layoutRecallSplit) ?: return
        val left = split.getChildAt(0)
        val right = split.getChildAt(1)
        if (isLandscape()) {
            split.orientation = LinearLayout.HORIZONTAL
            left.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            right.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.15f)
        } else {
            split.orientation = LinearLayout.VERTICAL
            left.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            right.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        if (bodyOpen) bindBodyOpen(true)
        else if (missLoop) bindMissPeek()
        else applyPortraitBodyGaps()
    }

    private fun missedCheckItems(): List<RecallCheckItem> {
        val out = mutableListOf<RecallCheckItem>()
        var i = 0
        while (i < items.size) {
            val hit = i < keyStates.size && (keyStates[i] == MARK_NO || keyStates[i] == MARK_GAP)
            if (!hit) {
                i++
                continue
            }
            val item = items[i]
            out.add(item)
            val end = (i + item.descendantCount).coerceAtMost(items.lastIndex)
            i++
            while (i <= end) {
                val childHit = i < keyStates.size &&
                    (keyStates[i] == MARK_NO || keyStates[i] == MARK_GAP)
                if (childHit && !headingShownInPeek(item, items[i])) break
                i++
            }
        }
        return out
    }

    /** 상위 빈칸 본문에 그 목차 줄이 있을 때만 건너뛴다. 본문 속 단어 일치는 보지 않는다. */
    private fun headingShownInPeek(parent: RecallCheckItem, child: RecallCheckItem): Boolean {
        val title = outlineHeadingText(child.heading)
        val head = child.heading.trim()
        if (title.isBlank() && head.isBlank()) return false
        return parent.peekText.lineSequence().any { line ->
            val t = line.trim()
            t == head || (title.isNotBlank() && outlineHeadingText(t) == title)
        }
    }

    private fun continueAfterGrade(g: Int, failKind: Int) {
        pendingGrade = g
        pendingFailKind = failKind
        val missed = missedCheckItems()
        if (missed.isNotEmpty()) startMissLoop(g, missed)
        else grade(g, failKind)
    }

    private fun startMissLoop(grade: Int, missed: List<RecallCheckItem>) {
        pendingGrade = grade
        missLoop = true
        missQueue = missed
        missIndex = 0
        missPeekOpen = false
        clearPeekLock()
        bodyOpen = false
        findViewById<View>(R.id.layoutRecallFailKind).visibility = View.GONE
        bindMissStep()
    }

    private fun bindMissStep() {
        val item = missQueue.getOrNull(missIndex) ?: run {
            finishMissLoop()
            return
        }
        val n = missQueue.size
        val last = missIndex >= n - 1
        val card = queue.getOrNull(index)
        val topic = card?.topicTitle.orEmpty().ifBlank { card?.title.orEmpty() }
        findViewById<LinearLayout>(R.id.layoutRecallRubric).visibility = View.GONE
        findViewById<View>(R.id.layoutRecallFailKind).visibility = View.GONE
        findViewById<TextView>(R.id.tvRecallSubject).text =
            listOfNotNull(
                card?.subject?.let { canonicalizeSubject(it) }?.ifBlank { null },
                topic.ifBlank { null }?.let { "「$it」" }
            ).joinToString("  ·  ")
        val headingTv = findViewById<TextView>(R.id.tvRecallTitle)
        headingTv.text = missStepTitle(item.heading)
        headingTv.animate().cancel()
        headingTv.alpha = 0.15f
        headingTv.animate().alpha(1f).setDuration(220).start()
        if (card != null) bindConfuseHint(card, item.heading) else {
            findViewById<TextView>(R.id.tvRecallConfuse).visibility = View.GONE
        }
        findViewById<TextView>(R.id.tvRecallHint).text =
            "빠진 항목 다시 쓰기  ${missIndex + 1} / $n  ·  같은 줄 위치를 보고 이 목차만"
        findViewById<TextView>(R.id.tvRecallGradeHint).text = ""
        findViewById<View>(R.id.tvRecallGradeHint).visibility = View.GONE
        bindRecallActionPad(false)
        val reveal = findViewById<MaterialButton>(R.id.btnRecallReveal)
        reveal.visibility = View.VISIBLE
        reveal.text = "이 항목 보기  ${missIndex + 1}/$n"
        reveal.animate().cancel()
        reveal.alpha = 0.35f
        reveal.animate().alpha(1f).setDuration(220).start()
        val skip = findViewById<MaterialButton>(R.id.btnRecallBody)
        skip.visibility = View.VISIBLE
        skip.text = if (last) {
            if (bodyOpen) "본문 접기" else "본문내용 보기"
        } else {
            "남은 빈칸 건너뛰기"
        }
        val next = findViewById<MaterialButton>(R.id.btnRecallConfirm)
        next.visibility = View.VISIBLE
        next.isEnabled = true
        next.text = if (!last) {
            "다음 빈칸  ${missIndex + 2}/$n"
        } else {
            lastMissConfirmLabel()
        }
        orderMissActions(missMode = true)
        if (bodyOpen) bindBodyOpen(true) else bindMissPeek()
        bindCoach()
        paintPeekButton()
    }

    private fun View.detachFromParent() {
        (parent as? ViewGroup)?.removeView(this)
    }

    private fun orderMissActions(missMode: Boolean) {
        val reveal = findViewById<View>(R.id.btnRecallReveal)
        val skip = findViewById<MaterialButton>(R.id.btnRecallBody)
        val next = findViewById<MaterialButton>(R.id.btnRecallConfirm)
        val row = findViewById<LinearLayout>(R.id.layoutRecallMissNav)
        val fail = findViewById<View>(R.id.layoutRecallFailKind)
        val parent = reveal.parent as? LinearLayout ?: return
        val floor = resources.getDimensionPixelSize(R.dimen.btn_min_height)
        val d = resources.displayMetrics.density
        val gap = (8 * d).toInt()
        val phonePort = !isLandscape() &&
            resources.configuration.smallestScreenWidthDp < 600
        val h = if (phonePort) {
            resources.getDimensionPixelSize(R.dimen.recall_phone_port_btn_height)
        } else {
            floor * 2
        }
        reveal.detachFromParent()
        skip.detachFromParent()
        next.detachFromParent()
        row.detachFromParent()
        fail.detachFromParent()
        parent.addView(reveal)
        val revealBtn = reveal as MaterialButton
        revealBtn.insetTop = 0
        revealBtn.insetBottom = 0
        revealBtn.textSize = if (missMode) 20f else 15f
        val tint = ContextCompat.getColor(this, if (missMode) R.color.miss_peek_btn else R.color.primary)
        revealBtn.backgroundTintList = ColorStateList.valueOf(tint)
        revealBtn.setTextColor(ContextCompat.getColor(this, R.color.text_on_header))
        fun dp(n: Int) = (n * d).toInt()
        val revealH = when {
            phonePort -> h
            missMode -> (h * 2 - dp(60)).coerceAtLeast(h)
            else -> h
        }
        revealBtn.minHeight = revealH
        revealBtn.minimumHeight = revealH
        val vPad = if (missMode) {
            if (phonePort) (16 * d).toInt() else h / 3
        } else {
            (12 * d).toInt()
        }
        revealBtn.setPaddingRelative(
            revealBtn.paddingStart,
            vPad,
            revealBtn.paddingEnd,
            vPad
        )
        revealBtn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            revealH
        )
        if (missMode) {
            val navH = if (phonePort) h else (h - dp(20)).coerceAtLeast(floor)
            flattenMissNav(next, navH, phonePort)
            flattenMissNav(skip, navH, phonePort)
            val lastMiss = missIndex >= missQueue.size - 1
            if (lastMiss) {
                skip.layoutParams = LinearLayout.LayoutParams(0, navH, 1f).apply { marginEnd = gap }
                next.layoutParams = LinearLayout.LayoutParams(0, navH, 1f)
                row.addView(skip)
                row.addView(next)
            } else {
                next.layoutParams = LinearLayout.LayoutParams(0, navH, 1f).apply { marginEnd = gap }
                skip.layoutParams = LinearLayout.LayoutParams(0, navH, 1f)
                row.addView(next)
                row.addView(skip)
            }
            row.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gap }
            row.visibility = View.VISIBLE
            parent.addView(row)
        } else {
            fun stylePair(btn: MaterialButton, height: Int) {
                btn.insetTop = 0
                btn.insetBottom = 0
                btn.includeFontPadding = false
                btn.gravity = Gravity.CENTER
                btn.minHeight = height
                btn.minimumHeight = height
                btn.isSingleLine = false
                btn.maxLines = 2
                btn.textSize = if (phonePort) 13f else 15f
                val padV = (8 * d).toInt()
                btn.setPaddingRelative(btn.paddingStart, padV, btn.paddingEnd, padV)
            }
            stylePair(skip, h)
            stylePair(next, h)
            row.gravity = Gravity.CENTER_VERTICAL
            skip.layoutParams = LinearLayout.LayoutParams(0, h, 1f).apply {
                marginEnd = gap
            }
            next.layoutParams = LinearLayout.LayoutParams(0, h, 1f)
            row.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = gap }
            row.addView(skip)
            row.addView(next)
            val showPair = skip.visibility == View.VISIBLE || next.visibility == View.VISIBLE
            row.visibility = if (showPair) View.VISIBLE else View.GONE
            parent.addView(row)
        }
        parent.addView(fail)
        val failH = if (phonePort) h else floor + dp(40)
        listOf(R.id.btnFailStructure, R.id.btnFailTip).forEach { id ->
            val btn = findViewById<MaterialButton>(id)
            btn.insetTop = 0
            btn.insetBottom = 0
            btn.minHeight = failH
            btn.minimumHeight = failH
            val lp = btn.layoutParams as LinearLayout.LayoutParams
            lp.height = failH
            btn.layoutParams = lp
        }
    }

    private fun flattenMissNav(btn: MaterialButton, height: Int, phonePort: Boolean) {
        btn.insetTop = 0
        btn.insetBottom = 0
        btn.gravity = Gravity.CENTER
        btn.includeFontPadding = false
        btn.minHeight = height
        btn.minimumHeight = height
        btn.maxLines = 2
        btn.isSingleLine = false
        btn.textSize = if (phonePort) 13f else 15f
        val padV = (6 * resources.displayMetrics.density).toInt()
        btn.setPaddingRelative(btn.paddingStart, padV, btn.paddingEnd, padV)
    }

    private fun confirmSkipMissLoop() {
        confirmAdvance(
            "남은 빈칸을 건너뛰고 다음 문제로 갈까요?",
            "건너뛰기",
            "취소"
        ) { finishMissLoop() }
    }

    private fun advanceMissLoop() {
        if (missIndex >= missQueue.size - 1) {
            finishMissLoop()
            return
        }
        missIndex++
        missPeekOpen = false
        bodyOpen = false
        clearPeekLock()
        bindMissStep()
    }

    private fun finishMissLoop() {
        missLoop = false
        missPeekOpen = false
        clearPeekLock()
        val g = pendingGrade ?: computedGrade() ?: return
        val kind = if (g == RecallStore.GRADE_GOOD) RecallStore.FAIL_NONE else pendingFailKind
        grade(g, kind)
    }

    private fun missStepTitle(heading: String): String {
        val t = outlineHeadingText(heading).ifBlank { heading.trim() }
        if (t.length <= 24) return t
        val mark = outlineMarkerOf(heading)
        return if (mark != "□") "$mark  세부 항목" else "세부 항목"
    }

    private fun peekLocked(): Boolean = SystemClock.elapsedRealtime() < peekLockUntil

    private val peekLockTick: Runnable = Runnable {
        if (!missLoop) return@Runnable
        paintPeekButton()
        if (peekLocked()) handler.postDelayed(peekLockTick, 200L)
    }

    private fun clearPeekLock() {
        peekLockUntil = 0L
        handler.removeCallbacks(peekLockTick)
    }

    private fun armPeekLock() {
        val sec = AppPrefs.getMissPeekCooldownSec(this)
        peekLockUntil = SystemClock.elapsedRealtime() + sec * 1000L
        handler.removeCallbacks(peekLockTick)
        paintPeekButton()
        handler.postDelayed(peekLockTick, 200L)
    }

    private fun paintPeekButton() {
        if (!missLoop) return
        val reveal = findViewById<MaterialButton>(R.id.btnRecallReveal) ?: return
        val left = peekLockUntil - SystemClock.elapsedRealtime()
        reveal.animate().cancel()
        reveal.alpha = 1f
        if (left > 0L) {
            val sec = ((left + 999L) / 1000L).toInt()
            reveal.text = "${sec}초 후 다시 보기"
            reveal.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.miss_peek_wait)
            )
            reveal.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        } else {
            val n = missQueue.size.coerceAtLeast(1)
            reveal.text = "이 항목 보기  ${missIndex + 1}/$n"
            reveal.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.miss_peek_btn)
            )
            reveal.setTextColor(ContextCompat.getColor(this, R.color.text_on_header))
        }
    }

    private fun bindMissPeek() {
        if (bodyOpen && !missPeekOpen) {
            bindBodyOpen(true)
            return
        }
        val land = isLandscape()
        val left = findViewById<TextView?>(R.id.tvRecallBodyLeft)
        val right = findViewById<TextView>(R.id.tvRecallBody)
        val text = missPeekStyled()
        if (missPeekOpen && text.isNotBlank()) {
            if (land && left != null) {
                left.text = text
                showRecallBodyPane(left = true, animate = true)
            } else {
                right.text = text
                showRecallBodyPane(left = false, animate = true)
            }
        } else {
            hideRecallBodyPanes()
        }
    }

    private fun missPeekStyled(): CharSequence {
        val item = missQueue.getOrNull(missIndex) ?: return ""
        val card = queue.getOrNull(index)
        val keep = card != null && CardStore.isLocallyEdited(this, card.id)
        val focus = missFocusIndex(item)
        if (focus < 0) {
            val raw = item.peekText.ifBlank { item.heading }.trim()
            return if (raw.isBlank()) "" else styledStudyAnswer(this, raw, keep)
        }
        val siblings = outlineSiblingIndices(focus)
        val ancestors = outlineAncestorIndices(focus)
        val sb = SpannableStringBuilder()
        val sub = ContextCompat.getColor(this, R.color.text_sub)
        val hot = ContextCompat.getColor(this, R.color.miss_peek_btn)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val focusPos = siblings.indexOf(focus).coerceAtLeast(0)
        ancestors.forEachIndexed { ai, idx ->
            val fade = if (night) {
                (0.20f - ai * 0.03f).coerceAtLeast(0.10f)
            } else {
                (0.42f - ai * 0.07f).coerceAtLeast(0.24f)
            }
            appendMissLine(sb, items[idx].heading, sub, fade, bold = false, sizeRel = 0.90f)
        }
        siblings.forEachIndexed { pos, si ->
            if (items[si].level == 0) blankBeforeMajor(sb)
            val dist = kotlin.math.abs(pos - focusPos)
            val missed = si < keyStates.size &&
                (keyStates[si] == MARK_NO || keyStates[si] == MARK_GAP)
            val current = si == focus
            when {
                current -> appendMissLine(sb, items[si].heading, hot, 1f, bold = true, sizeRel = 1.06f)
                missed -> appendMissLine(
                    sb,
                    items[si].heading,
                    hot,
                    (0.68f - dist * 0.05f).coerceAtLeast(0.46f),
                    bold = true,
                    sizeRel = 1f
                )
                else -> appendMissLine(
                    sb,
                    items[si].heading,
                    sub,
                    if (night) {
                        (0.24f - dist * 0.03f).coerceAtLeast(0.12f)
                    } else {
                        (0.55f - dist * 0.07f).coerceAtLeast(0.28f)
                    },
                    bold = false,
                    sizeRel = 0.96f
                )
            }
            if (current) {
                val body = missPeekBody(item)
                if (body.isNotBlank()) {
                    sb.append(styledStudyAnswer(this, squeezeOutlineHeadingGaps(body), keep))
                }
            }
        }
        while (sb.isNotEmpty() && sb.last() == '\n') sb.delete(sb.length - 1, sb.length)
        return sb
    }

    private fun missFocusIndex(item: RecallCheckItem): Int {
        val byRef = items.indexOfFirst { it === item }
        if (byRef >= 0) return byRef
        return items.indexOfFirst { it.heading == item.heading && it.level == item.level }
    }

    private fun outlineParentIndex(i: Int): Int {
        if (i !in items.indices) return -1
        val lv = items[i].level
        for (j in i - 1 downTo 0) if (items[j].level < lv) return j
        return -1
    }

    private fun outlineSiblingIndices(i: Int): List<Int> {
        if (i !in items.indices) return emptyList()
        val lv = items[i].level
        val p = outlineParentIndex(i)
        val stopLv = if (p >= 0) items[p].level else -1
        val out = mutableListOf<Int>()
        var k = p + 1
        while (k < items.size && items[k].level > stopLv) {
            if (items[k].level == lv) out.add(k)
            val start = k
            k++
            while (k < items.size && items[k].level > items[start].level) k++
        }
        return if (out.contains(i)) out else listOf(i)
    }

    private fun outlineAncestorIndices(i: Int, max: Int = 2): List<Int> {
        val out = mutableListOf<Int>()
        var p = outlineParentIndex(i)
        while (p >= 0 && out.size < max) {
            out.add(p)
            p = outlineParentIndex(p)
        }
        return out.asReversed()
    }

    /** 소목차·설명 바로 다음 대목차는 한 줄 띄운다. 대목차끼리는 붙인다. */
    private fun blankBeforeMajor(sb: SpannableStringBuilder) {
        if (sb.isEmpty()) return
        val prev = sb.trimEnd('\n').lineSequence().lastOrNull()?.trim().orEmpty()
        if (prev.isBlank()) return
        val prevMajor = outlineMarkerOf(prev) != "□" && outlineDepthOf(prev) == 0
        if (prevMajor) return
        if (!sb.endsWith("\n")) sb.append('\n')
        if (!sb.endsWith("\n\n")) sb.append('\n')
    }

    private fun missPeekBody(item: RecallCheckItem): String {
        val raw = item.peekText.ifBlank { item.heading }.trim()
        if (raw.isBlank()) return ""
        val head = item.heading.trim()
        val title = outlineHeadingText(item.heading)
        val first = raw.lineSequence().firstOrNull().orEmpty().trim()
        val dropHead = first == head ||
            first == title ||
            outlineHeadingText(first) == title
        return if (dropHead) raw.substringAfter('\n', "").trimStart('\n', '\r') else raw
    }

    private fun appendMissLine(
        sb: SpannableStringBuilder,
        text: String,
        color: Int,
        alpha: Float,
        bold: Boolean,
        sizeRel: Float
    ) {
        val line = text.trim()
        if (line.isBlank()) return
        val start = sb.length
        sb.append(line)
        val end = sb.length
        sb.append('\n')
        sb.setSpan(
            ForegroundColorSpan(colorAlpha(color, alpha)),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (bold) {
            sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (sizeRel != 1f) {
            sb.setSpan(RelativeSizeSpan(sizeRel), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun colorAlpha(color: Int, a: Float): Int {
        val alpha = (Color.alpha(color) * a).toInt().coerceIn(0, 255)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun showFailKind(g: Int) {
        pendingGrade = g
        findViewById<View>(R.id.btnRecallConfirm).visibility = View.GONE
        findViewById<View>(R.id.layoutRecallFailKind).visibility = View.VISIBLE
        val hint = findViewById<TextView>(R.id.tvRecallGradeHint)
        hint.visibility = View.VISIBLE
        hint.text = "확정 등급 「${gradeLabel(g)}」  ·  막힌 이유를 고르세요"
        bindRecallActionPad(true)
    }

    private fun willQueueRetry(card: Card? = null, g: Int? = null): Boolean {
        if (caseMode) return false
        val target = card ?: queue.getOrNull(index) ?: return false
        val grade = g ?: pendingGrade ?: return false
        if (grade == RecallStore.GRADE_GOOD) return false
        if (target.id in retried) return false
        return pendingRetry.none { it.id == target.id }
    }

    /** 한 바퀴가 끝난 뒤에만 못 한 장을 붙인다. 마지막 장에서 재시도가 남으면 안내한다. */
    private fun lastMissConfirmLabel(): String {
        val moreNow = index < queue.size - 1
        if (moreNow) return "다음 문제 인출하기"
        val later = willQueueRetry() || pendingRetry.isNotEmpty()
        return if (later) "못 한 장 다시 인출하기" else "다음 문제 인출하기"
    }

    private fun grade(g: Int, failKind: Int = RecallStore.FAIL_NONE) {
        val card = queue.getOrNull(index) ?: return
        val miss = selfMissCount()
        pendingFlush.add(PendingGrade(card, g, failKind, miss))
        results.add(card to g)
        if (willQueueRetry(card, g)) pendingRetry.add(card)
        index++
        if (index % RecallSessionStore.CHECKPOINT == 0) flushCheckpoint()
        showCard()
    }

    private fun flushCheckpoint() {
        pendingFlush.forEach { persistGrade(it) }
        pendingFlush.clear()
        RecallSessionStore.save(
            this,
            RecallSessionSnap(
                subject = sessionSubject,
                period = sessionPeriod,
                caseMode = caseMode,
                unseen = unseenMode,
                bodyWrite = bodyWriteForced,
                retrain = retrainMode,
                forcedIds = originalForcedIds,
                queueIds = queue.map { it.id },
                index = index,
                resultIds = results.map { it.first.id },
                resultGrades = results.map { it.second },
                retried = retried.toList(),
                pendingRetry = pendingRetry.map { it.id },
                selfMissByCard = selfMissByCard.toMap(),
                failKindByCard = failKindByCard.toMap(),
                baseCount = baseCount,
                date = TodayTtsStore.todayKey()
            )
        )
    }

    private fun persistGrade(p: PendingGrade) {
        if (p.card.id.startsWith("case_")) return
        val before = RecallStore.recallCount(this, p.card.id)
        RecallStore.record(this, p.card, p.grade, p.failKind)
        val after = RecallStore.recallCount(this, p.card.id)
        val mile = StudyProgressStore.achieveMilestone(before, after)
        if (mile != null) {
            val title = p.card.topicTitle.ifBlank { p.card.front }
            achieveHits.add(AchieveHit(title, before, after, mile))
        }
        selfMissByCard[p.card.id] = maxOf(selfMissByCard[p.card.id] ?: 0, p.selfMiss)
        if (p.failKind != RecallStore.FAIL_NONE) failKindByCard[p.card.id] = p.failKind
        if (intent.getBooleanExtra(EXTRA_RECALL_FROM_QUEST, false)) {
            val quest = DailyQuestStore.openQuestForCard(this, p.card.id)
            if (quest != null) {
                val bodyQuest = quest.type == DailyQuestStore.TYPE_BODY
                if (!bodyQuest || p.grade != RecallStore.GRADE_MISS) {
                    DailyQuestStore.bump(this, quest.id)
                }
            }
        }
    }

    private fun restoreSession(snap: RecallSessionSnap): List<Card> {
        val byId = recallCardsById()
        val restored = snap.queueIds.mapNotNull { byId[it] }
        if (restored.isEmpty()) return emptyList()
        index = snap.index.coerceIn(0, restored.size)
        results.clear()
        val n = minOf(snap.resultIds.size, snap.resultGrades.size)
        for (i in 0 until n) {
            val card = byId[snap.resultIds[i]] ?: continue
            results.add(card to snap.resultGrades[i])
        }
        retried.clear()
        retried.addAll(snap.retried)
        pendingRetry.clear()
        snap.pendingRetry.mapNotNull { byId[it] }.forEach { pendingRetry.add(it) }
        selfMissByCard.clear()
        selfMissByCard.putAll(snap.selfMissByCard)
        failKindByCard.clear()
        failKindByCard.putAll(snap.failKindByCard)
        pendingFlush.clear()
        baseCount = when {
            snap.baseCount > 0 -> snap.baseCount
            snap.retried.isNotEmpty() && snap.pendingRetry.isEmpty() &&
                restored.size > snap.retried.size -> restored.size - snap.retried.size
            else -> restored.size
        }
        return restored
    }

    private fun recallProgressLabel(): String {
        val base = if (baseCount > 0) baseCount else queue.size
        val retryN = (queue.size - base).coerceAtLeast(0)
        return if (index < base || retryN == 0) {
            "${index + 1} / $base"
        } else {
            "${base}장  ·  재시도 ${index - base + 1} / $retryN"
        }
    }

    private fun refreshQueueFromStore() {
        if (caseMode) return
        val byId = CardStore.getAllCards(this).associateBy { it.id }
        queue = queue.map { old ->
            if (old.id.startsWith("case_")) old else byId[old.id] ?: old
        }
    }

    private fun recallCardsById(): Map<String, Card> {
        val map = CardStore.getAllCards(this).associateBy { it.id }.toMutableMap()
        MockExamRepository.loadMockExams(this).forEach { item ->
            val card = MockExamRepository.toRecallCard(item)
            map.putIfAbsent(card.id, card)
        }
        return map
    }

    private fun showResult() {
        handler.removeCallbacks(tick)
        StudyTimerPulse.stop(findViewById(R.id.tvRecallTimer))
        pendingFlush.forEach { persistGrade(it) }
        pendingFlush.clear()
        RecallSessionStore.markFinished(this, sideSession())
        if (intent.getBooleanExtra(EXTRA_RECALL_FROM_QUEST, false)) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
            swallowBackBriefly(1600L)
            if (isTaskRoot) {
                startActivity(
                    Intent(this, QuestActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
            window.decorView.post {
                if (!isFinishing) finish()
            }
            return
        }
        val conceptResults = results.filter { !it.first.id.startsWith("case_") }
        if (boostMode) {
            DailyQuestStore.appendBoostFromSession(this, conceptResults, selfMissByCard, failKindByCard)
        } else if (!caseMode && !fromCards && !retrainMode) {
            DailyQuestStore.rebuildFromSession(
                this,
                conceptResults,
                selfMissByCard,
                failKindByCard
            )
        }
        if (retrainMode) DailyQuestStore.clearRetrain(this)
        setContentView(R.layout.activity_recall_result)
        val miss = results.count { it.second == RecallStore.GRADE_MISS }
        val half = results.count { it.second == RecallStore.GRADE_HALF }
        val good = results.count { it.second == RecallStore.GRADE_GOOD }
        val pulse = when {
            caseMode -> ""
            retrainMode || boostMode -> {
                SkillPulseStore.capture(this)
                ""
            }
            else -> SkillPulseStore.recordSession(this, good, half, miss)
        }
        val summary = when {
            retrainMode ->
                "다시 인출 ${good + half + miss}장  ·  잘 떠올림 ${good}  ·  반쯤 ${half}  ·  거의 못함 ${miss}\n오늘 훈련 세트가 끝났습니다."
            boostMode ->
                "보강 ${good + half + miss}장  ·  잘 떠올림 ${good}  ·  반쯤 ${half}  ·  거의 못함 ${miss}\n막힌 장만 보강 퀘스트로 넣었어요. 쓰고 나서 한 세트가 끝입니다."
            else ->
                "잘 떠올림 ${good}  ·  반쯤 ${half}  ·  거의 못함 ${miss}\n막힌 장은 퀘스트에서 다시 쓴 뒤, 그 장만 다시 인출하세요."
        }
        findViewById<TextView>(R.id.tvRecallResultSummary).text =
            if (pulse.isBlank()) summary else "$summary\n$pulse"
        val tvAchieved = findViewById<TextView>(R.id.tvRecallResultAchieved)
        if (achieveHits.isEmpty()) {
            tvAchieved.visibility = View.GONE
        } else {
            tvAchieved.visibility = View.VISIBLE
            tvAchieved.text = achieveHits.joinToString("\n") { hit ->
                "${hit.title} ${hit.before} → ${hit.after}회 · ${hit.milestone}회 달성"
            }
        }
        val quests = DailyQuestStore.todayQuests(this)
        val boostQuests = quests.filter { DailyQuestStore.isBoostQuest(it) && !it.done }
        findViewById<TextView>(R.id.tvRecallResultQuests).text = when {
            retrainMode -> "채운 장을 다시 풀어 본 결과입니다."
            boostMode && boostQuests.isEmpty() -> "이번 세트에서 막힌 장이 없어서 보강 퀘스트가 없어요. 더 하려면 보강학습을 한 번 더 열면 됩니다."
            boostMode -> boostQuests.joinToString("\n") { q -> "· ${q.title}" }
            caseMode -> "사례 인출은 퀘스트를 새로 만들지 않아요. 약했던 사례는 모의고사에서 다시 쓰세요."
            quests.isEmpty() -> "오늘은 막힌 장이 없어서 추가 퀘스트가 없어요."
            else -> quests.joinToString("\n") { q -> "· ${q.title}" }
        }
        val btnPr = findViewById<View>(R.id.btnRecallOpenMissed)
        btnPr.visibility = when {
            retrainMode -> View.GONE
            boostMode -> if (boostQuests.isEmpty()) View.GONE else View.VISIBLE
            quests.isEmpty() -> View.GONE
            else -> View.VISIBLE
        }
        btnPr.setOnClickListener {
            startActivity(Intent(this, QuestActivity::class.java))
            finish()
        }
        val listen = DailyQuestStore.listenIds(this)
        val btnTts = findViewById<View>(R.id.btnRecallOpenTts)
        btnTts.visibility = if (listen.isEmpty()) View.GONE else View.VISIBLE
        btnTts.setOnClickListener {
            startActivity(Intent(this, TodayTtsActivity::class.java))
        }
        val retrainIds = DailyQuestStore.retrainIds(this)
        val btnRetrain = findViewById<View>(R.id.btnRecallOpenQuests)
        btnRetrain.visibility = if (retrainMode || retrainIds.isEmpty()) View.GONE else View.VISIBLE
        btnRetrain.setOnClickListener {
            val openWrite = DailyQuestStore.openQuests(this)
                .any { it.type == DailyQuestStore.TYPE_WRITE || it.type == DailyQuestStore.TYPE_BODY }
            if (openWrite) {
                Toast.makeText(this, "먼저 퀘스트로 부족한 부분을 채우세요", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this, QuestActivity::class.java))
                finish()
                return@setOnClickListener
            }
            startActivity(
                Intent(this, RecallActivity::class.java)
                    .putStringArrayListExtra(EXTRA_RECALL_CARD_IDS, ArrayList(retrainIds))
                    .putExtra(EXTRA_RECALL_RETRAIN, true)
            )
            finish()
        }
        findViewById<View>(R.id.btnRecallHome).setOnClickListener { finish() }
        fillButtonRow(findViewById(R.id.layoutRecallResultRow1))
        fillButtonRow(findViewById(R.id.layoutRecallResultRow2))
        bindResultActionButtons()
        bindCoach(
            R.id.tvRecallResultCoach,
            "recall_result",
            when {
                retrainMode -> CoachHints.RESULT
                quests.any { it.type == DailyQuestStore.TYPE_BODY } -> CoachHints.RESULT_BODY
                else -> CoachHints.RESULT
            }
        )
    }

    private fun fillButtonRow(row: LinearLayout?) {
        if (row == null) return
        val vis = (0 until row.childCount).map { row.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
        val gap = (6 * resources.displayMetrics.density).toInt()
        vis.forEachIndexed { i, v ->
            val lp = v.layoutParams as LinearLayout.LayoutParams
            lp.width = 0
            lp.weight = 1f
            lp.marginStart = if (i == 0) 0 else gap
            lp.marginEnd = 0
            v.layoutParams = lp
        }
        row.visibility = if (vis.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 가로모드 결과 버튼 높이를 목차학습(한 단계 열기)과 같게 104dp로 맞춘다. */
    private fun bindResultActionButtons() {
        val land = isLandscape()
        val floor = resources.getDimensionPixelSize(R.dimen.btn_min_height)
        val h = if (land) floor * 2 else floor
        val padV = (8 * resources.displayMetrics.density).toInt()
        listOf(
            R.id.btnRecallOpenMissed,
            R.id.btnRecallOpenTts,
            R.id.btnRecallOpenQuests,
            R.id.btnRecallHome
        ).forEach { id ->
            val btn = findViewById<MaterialButton?>(id) ?: return@forEach
            btn.insetTop = 0
            btn.insetBottom = 0
            btn.includeFontPadding = false
            btn.gravity = Gravity.CENTER
            btn.minHeight = h
            btn.minimumHeight = h
            btn.isSingleLine = false
            btn.maxLines = 2
            btn.setPaddingRelative(btn.paddingStart, padV, btn.paddingEnd, padV)
            val lp = btn.layoutParams as LinearLayout.LayoutParams
            lp.height = h
            btn.layoutParams = lp
        }
    }

    companion object {
        private const val MARK_NONE = 0
        private const val MARK_YES = 1
        private const val MARK_NO = 2
        private const val MARK_GAP = 3
        private const val THINK_SEC = 90
        private const val BODY_THINK_SEC = 240
        private const val CASE_THINK_SEC = 180
    }

    private data class PendingGrade(
        val card: Card,
        val grade: Int,
        val failKind: Int,
        val selfMiss: Int
    )

    private data class AchieveHit(
        val title: String,
        val before: Int,
        val after: Int,
        val milestone: Int
    )
}
