package com.example.adminmemo

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView

class RecallPickActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recall_pick)
        findViewById<CardView>(R.id.tileRecallAll).setOnClickListener { startRecall(ALL_SUBJECTS_KEY, 0) }
        findViewById<CardView>(R.id.tileRecallPeriod1).setOnClickListener { startRecall(ALL_SUBJECTS_KEY, 1) }
        findViewById<CardView>(R.id.tileRecallPeriod2).setOnClickListener { startRecall(ALL_SUBJECTS_KEY, 2) }
        findViewById<CardView>(R.id.tileRecallSubject).setOnClickListener {
            val snap = todayUnfinished()
            if (snap != null && RecallSessionStore.pickTile(snap) == "one") {
                startRecall(snap.subject, 0)
                return@setOnClickListener
            }
            startActivity(
                Intent(this, SubjectSelectActivity::class.java)
                    .putExtra(EXTRA_PURPOSE, PURPOSE_RECALL)
            )
        }
        findViewById<CardView>(R.id.tileRecallCase).setOnClickListener {
            startRecall(ALL_SUBJECTS_KEY, 0, caseMode = true)
        }
        findViewById<CardView>(R.id.tileRecallUnseen).setOnClickListener {
            startRecall(ALL_SUBJECTS_KEY, 0, unseen = true)
        }
        findViewById<View>(R.id.btnTodayLoadMinus).setOnClickListener {
            if (!guardTodayLoadUnlocked()) return@setOnClickListener
            StudyLoadStore.setTodayOverrideCards(this, StudyLoadStore.todayCards(this) - 1)
            bindTodayLoad()
        }
        findViewById<View>(R.id.btnTodayLoadPlus).setOnClickListener {
            if (!guardTodayLoadUnlocked()) return@setOnClickListener
            StudyLoadStore.setTodayOverrideCards(this, StudyLoadStore.todayCards(this) + 1)
            bindTodayLoad()
        }
    }

    override fun onStart() {
        super.onStart()
        bindCoach(R.id.tvRecallPickCoach, "pick", CoachHints.PICK)
        bindContinueBadges()
        bindTodayLoad()
        if (FirebaseSyncManager.isSignedIn()) {
            FirebaseSyncManager.syncProgressNow(this) { _, _ ->
                runOnUiThread {
                    if (!isDestroyed) {
                        bindContinueBadges()
                        bindTodayLoad()
                    }
                }
            }
        }
    }

    private fun bindTodayLoad() {
        val n = StudyLoadStore.todayCards(this)
        val plan = StudyLoadStore.plannedTodayCards(this)
        val min = StudyLoadStore.todayMinutes(this)
        val dow = StudyLoadStore.weekdayLabel(StudyLoadStore.dowAt())
        val over = StudyLoadStore.hasTodayOverride(this)
        val locked = todayUnfinished() != null
        findViewById<TextView>(R.id.tvTodayLoadCount).text = "오늘 ${n}장"
        val planTv = findViewById<TextView>(R.id.tvTodayLoadPlan)
        val day = dow.take(1)
        val minus = findViewById<View>(R.id.btnTodayLoadMinus)
        val plus = findViewById<View>(R.id.btnTodayLoadPlus)
        val max = StudyLoadStore.todayOverrideMax(this)
        if (locked) {
            planTv.text = "시작한 인출은 장수를 바꿀 수 없습니다"
            minus.isEnabled = false
            plus.isEnabled = false
            minus.alpha = 0.4f
            plus.alpha = 0.4f
        } else {
            planTv.text = if (over) {
                if (min <= 0) "평소 $day 휴식" else "평소 $day ${StudyLoadStore.formatMinutes(min)} · ${plan}장"
            } else {
                "평소 분량"
            }
            minus.isEnabled = n > 0
            plus.isEnabled = n < max
            minus.alpha = if (n > 0) 1f else 0.35f
            plus.alpha = if (n < max) 1f else 0.35f
        }
    }

    private fun guardTodayLoadUnlocked(): Boolean {
        if (todayUnfinished() == null) return true
        Toast.makeText(this, "이미 학습을 시작해서 오늘 학습할 문제는 바꿀 수 없습니다.", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun todayUnfinished(): RecallSessionSnap? {
        val snap = RecallSessionStore.load(this) ?: return null
        if (!RecallSessionStore.unfinished(snap) || !RecallSessionStore.isToday(snap)) return null
        return snap
    }

    private fun bindContinueBadges() {
        val defaults = mapOf(
            R.id.tvRecallP1Sub to StudyProgressStore.periodLabel(this, 1),
            R.id.tvRecallP2Sub to StudyProgressStore.periodLabel(this, 2),
            R.id.tvRecallCaseSub to "결론 → 이유 → 목차",
            R.id.tvRecallUnseenSub to "이번 달에 아직 인출하지 않은 주제"
        )
        defaults.forEach { (id, text) ->
            findViewById<TextView>(id).apply {
                this.text = text
                visibility = View.VISIBLE
            }
        }
        bindPeriodRecommend()
        // 3·4페이즈는 사례 인출이 중심이라 사례 타일을 강조한다.
        findViewById<TextView>(R.id.tvRecallCaseReco).visibility =
            if (PhaseStore.current(this) >= 3) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvRecallSubjectNext).visibility = View.GONE
        findViewById<TextView>(R.id.tvRecallAllSub).visibility = View.GONE
        val snap = todayUnfinished()
        val tile = snap?.let { RecallSessionStore.pickTile(it) }
        val left = if (snap != null) (snap.queueIds.size - snap.index).coerceAtLeast(0) else 0
        listOf(
            Triple(R.id.tvRecallSubjectBadge, R.id.tvRecallSubjectCont, "one"),
            Triple(R.id.tvRecallAllBadge, R.id.tvRecallAllCont, "all"),
            Triple(R.id.tvRecallP1Badge, R.id.tvRecallP1Cont, "p1"),
            Triple(R.id.tvRecallP2Badge, R.id.tvRecallP2Cont, "p2"),
            Triple(R.id.tvRecallCaseBadge, R.id.tvRecallCaseCont, "case"),
            Triple(R.id.tvRecallUnseenBadge, R.id.tvRecallUnseenCont, "unseen")
        ).forEach { (badgeId, contId, key) ->
            val busy = tile == key
            bindStatusBadge(
                findViewById(badgeId),
                done = false,
                inProgress = busy,
                n = if (busy) left else 0
            )
            findViewById<TextView>(contId).visibility = if (busy) View.VISIBLE else View.GONE
        }
    }

    /** 2페이즈: 전날과 반대 교시에 추천 뱃지를 단다. 이미 했으면 완료로 바꾼다. */
    private fun bindPeriodRecommend() {
        val reco = PhaseStore.recommendedPeriod(this)
        listOf(1 to R.id.tvRecallP1Reco, 2 to R.id.tvRecallP2Reco).forEach { (period, id) ->
            val tv = findViewById<TextView>(id)
            if (reco != period) {
                tv.visibility = View.GONE
            } else {
                tv.visibility = View.VISIBLE
                tv.text = if (PhaseStore.periodDoneToday(this, period)) "오늘 완료" else "추천"
            }
        }
    }

    private fun startRecall(subject: String, period: Int, caseMode: Boolean = false, unseen: Boolean = false) {
        startActivity(
            Intent(this, RecallActivity::class.java)
                .putExtra(EXTRA_SUBJECT, subject)
                .putExtra(EXTRA_RECALL_PERIOD, period)
                .putExtra(EXTRA_RECALL_CASE, caseMode)
                .putExtra(EXTRA_RECALL_UNSEEN, unseen)
        )
    }
}
