package com.example.adminmemo

import android.content.Intent
import android.os.Bundle
import androidx.cardview.widget.CardView

class ExamPickActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_exam_pick)
        findViewById<android.widget.TextView>(R.id.tvExamP1Sub).text =
            "${StudyProgressStore.periodLabel(this, 1)}  ·  100분"
        findViewById<android.widget.TextView>(R.id.tvExamP2Sub).text =
            "${StudyProgressStore.periodLabel(this, 2)}  ·  100분"
        findViewById<CardView>(R.id.tileExamPeriod1).setOnClickListener { startPeriod(1) }
        findViewById<CardView>(R.id.tileExamPeriod2).setOnClickListener { startPeriod(2) }
        findViewById<CardView>(R.id.tileExamDrill).setOnClickListener {
            startActivity(
                Intent(this, SubjectSelectActivity::class.java)
                    .putExtra(EXTRA_PURPOSE, PURPOSE_EXAM)
            )
        }
    }

    override fun onStart() {
        super.onStart()
        bindPeriodReco()
    }

    /** 4페이즈: 오늘 볼 교시에 추천, 이미 본 교시에 완료 뱃지를 단다. */
    private fun bindPeriodReco() {
        val todo = PhaseStore.examPeriodsToday(this)
        val done = PhaseStore.examPeriodsDoneToday(this)
        val phase4 = PhaseStore.current(this) == 4
        listOf(1 to R.id.tvExamP1Reco, 2 to R.id.tvExamP2Reco).forEach { (period, id) ->
            val tv = findViewById<android.widget.TextView>(id)
            when {
                !phase4 -> tv.visibility = android.view.View.GONE
                period in todo -> {
                    tv.text = "오늘 추천"
                    tv.visibility = android.view.View.VISIBLE
                }
                period in done -> {
                    tv.text = "오늘 완료"
                    tv.visibility = android.view.View.VISIBLE
                }
                else -> tv.visibility = android.view.View.GONE
            }
        }
    }

    private fun startPeriod(period: Int) {
        startActivity(
            Intent(this, ExamSessionActivity::class.java)
                .putExtra(ExamSessionActivity.EXTRA_PERIOD, period)
        )
    }
}
