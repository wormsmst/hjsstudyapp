package com.example.adminmemo

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

class StudyLoadActivity : BaseActivity() {

    /** 화면에서 보고 있는 페이즈. 현재 페이즈와 달라도 미리 설정해 둘 수 있다. */
    private var selected = 1

    private val chips = mutableListOf<TextView>()

    private class Stepper(
        val root: View,
        val value: TextView,
        val hint: TextView,
        val minus: TextView,
        val plus: TextView
    )

    private lateinit var caseTimeStep: Stepper
    private lateinit var casePerHourStep: Stepper
    private lateinit var questPerHalfStep: Stepper
    private lateinit var examShareStep: Stepper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_study_load)
        selected = PhaseStore.current(this)
        stackIfNarrow(findViewById(R.id.rowLoadPairTop), 10)
        stackIfNarrow(findViewById(R.id.rowForecastPair), 14)
        buildPhaseChips()
        buildPhase3Steppers()
        findViewById<TextView>(R.id.btnHalfMinus).setOnClickListener {
            StudyLoadStore.setCardsPerHalfFor(this, selected, StudyLoadStore.cardsPerHalfFor(this, selected) - 1)
            bindAll()
        }
        findViewById<TextView>(R.id.btnHalfPlus).setOnClickListener {
            StudyLoadStore.setCardsPerHalfFor(this, selected, StudyLoadStore.cardsPerHalfFor(this, selected) + 1)
            bindAll()
        }
        findViewById<TextView>(R.id.btnComplyMinus).setOnClickListener {
            StudyLoadStore.stepComplyPct(this, -1)
            bindAll()
        }
        findViewById<TextView>(R.id.btnComplyPlus).setOnClickListener {
            StudyLoadStore.stepComplyPct(this, 1)
            bindAll()
        }
        findViewById<TextView>(R.id.btnNewMinus).setOnClickListener {
            StudyLoadStore.stepNewPerDay(this, -1)
            bindAll()
        }
        findViewById<TextView>(R.id.btnNewPlus).setOnClickListener {
            StudyLoadStore.stepNewPerDay(this, 1)
            bindAll()
        }
        bindDays()
        bindAll()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildPhaseChips() {
        val row = findViewById<LinearLayout>(R.id.rowPhaseChips)
        val gap = resources.getDimensionPixelSize(R.dimen.btn_gap)
        for (n in 1..PhaseStore.COUNT) {
            val tv = TextView(this)
            tv.gravity = Gravity.CENTER
            tv.includeFontPadding = false
            tv.textSize = 14f
            tv.minHeight = resources.getDimensionPixelSize(R.dimen.btn_sub_height)
            tv.isClickable = true
            tv.isFocusable = true
            tv.contentDescription = "${n}페이즈 설정 보기"
            tv.setOnClickListener {
                selected = n
                bindAll()
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (n > 1) lp.marginStart = gap
            row.addView(tv, lp)
            chips.add(tv)
        }
    }

    private fun bindPhaseChips() {
        val current = PhaseStore.current(this)
        chips.forEachIndexed { i, tv ->
            val n = i + 1
            val on = n == selected
            val bg = GradientDrawable()
            bg.cornerRadius = dp(12).toFloat()
            if (on) {
                bg.setColor(ContextCompat.getColor(this, R.color.primary))
            } else {
                bg.setColor(ContextCompat.getColor(this, R.color.bg_card))
                bg.setStroke(dp(1), ContextCompat.getColor(this, R.color.primary))
            }
            tv.background = bg
            tv.setTextColor(ContextCompat.getColor(this, if (on) R.color.text_on_header else R.color.text_main))
            tv.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            tv.text = if (n == current) "${n}페이즈\n(현재)" else "${n}페이즈"
        }
    }

    private fun addStepper(host: LinearLayout, title: String, desc: String): Stepper {
        val root = LayoutInflater.from(this).inflate(R.layout.view_load_stepper, host, false)
        root.findViewById<TextView>(R.id.tvStepTitle).text = title
        val minus = root.findViewById<TextView>(R.id.btnStepMinus)
        val plus = root.findViewById<TextView>(R.id.btnStepPlus)
        minus.contentDescription = "$desc 줄이기"
        plus.contentDescription = "$desc 늘리기"
        host.addView(root)
        return Stepper(
            root,
            root.findViewById(R.id.tvStepValue),
            root.findViewById(R.id.tvStepHint),
            minus,
            plus
        )
    }

    private fun buildPhase3Steppers() {
        val host = findViewById<LinearLayout>(R.id.layoutPhase3)
        caseTimeStep = addStepper(host, "사례 학습 비율", "사례 학습 비율")
        casePerHourStep = addStepper(host, "사례 시간당 문제 수", "사례 시간당 문제 수")
        questPerHalfStep = addStepper(host, "퀘스트 인출 30분당 문제 수", "퀘스트 인출 30분당 문제 수")
        caseTimeStep.minus.setOnClickListener {
            StudyLoadStore.stepCaseRatio(this, -1)
            bindAll()
        }
        caseTimeStep.plus.setOnClickListener {
            StudyLoadStore.stepCaseRatio(this, 1)
            bindAll()
        }
        casePerHourStep.minus.setOnClickListener {
            StudyLoadStore.stepCasePerHour(this, -1)
            bindAll()
        }
        casePerHourStep.plus.setOnClickListener {
            StudyLoadStore.stepCasePerHour(this, 1)
            bindAll()
        }
        questPerHalfStep.minus.setOnClickListener {
            StudyLoadStore.setQuestPerHalf(this, StudyLoadStore.questPerHalf(this) - 1)
            bindAll()
        }
        questPerHalfStep.plus.setOnClickListener {
            StudyLoadStore.setQuestPerHalf(this, StudyLoadStore.questPerHalf(this) + 1)
            bindAll()
        }
        examShareStep = addStepper(host, "사례 복습 비율 (퀘스트 시간 중)", "사례 복습 비율")
        examShareStep.minus.setOnClickListener {
            StudyLoadStore.stepExamCaseShare(this, -1)
            bindAll()
        }
        examShareStep.plus.setOnClickListener {
            StudyLoadStore.stepExamCaseShare(this, 1)
            bindAll()
        }
    }

    /**
     * 스테퍼 −/+ 가 최소 가로폭(폰 90 / 태블릿 110)이라 둘이 나란히 놓으면
     * 좁은 화면에서는 넘친다. 폭이 700dp 미만이면 위아래로 쌓는다.
     */
    private fun stackIfNarrow(row: LinearLayout, gapDp: Int) {
        if (resources.configuration.screenWidthDp >= 700) return
        val d = resources.displayMetrics.density
        row.orientation = LinearLayout.VERTICAL
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            val lp = child.layoutParams as LinearLayout.LayoutParams
            lp.width = LinearLayout.LayoutParams.MATCH_PARENT
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
            lp.weight = 0f
            lp.marginStart = 0
            lp.marginEnd = 0
            lp.topMargin = if (i == 0) 0 else (gapDp * d).toInt()
            child.layoutParams = lp
            if (child !is androidx.cardview.widget.CardView) {
                child.setPadding(0, child.paddingTop, 0, child.paddingBottom)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CardRepository.invalidateCache()
        bindAll()
    }

    private fun bindDays() {
        val box = findViewById<LinearLayout>(R.id.layoutLoadDays)
        box.removeAllViews()
        val inf = LayoutInflater.from(this)
        StudyLoadStore.weekDays.forEach { (dow, label) ->
            val row = inf.inflate(R.layout.item_study_load_day, box, false)
            row.tag = dow
            row.findViewById<TextView>(R.id.tvLoadDay).text = label
            row.findViewById<CheckBox>(R.id.chkLoadRest).setOnCheckedChangeListener { _, rest ->
                StudyLoadStore.setRest(this, dow, rest)
                bindRow(row, dow)
                bindSummary()
            }
            row.findViewById<TextView>(R.id.btnLoadMinus).setOnClickListener {
                val next = StudyLoadStore.minutesFor(this, dow) - StudyLoadStore.STEP_MIN
                StudyLoadStore.setMinutes(this, dow, next)
                bindRow(row, dow)
                bindSummary()
            }
            row.findViewById<TextView>(R.id.btnLoadPlus).setOnClickListener {
                val next = StudyLoadStore.minutesFor(this, dow) + StudyLoadStore.STEP_MIN
                StudyLoadStore.setMinutes(this, dow, next)
                bindRow(row, dow)
                bindSummary()
            }
            box.addView(row)
        }
    }

    private fun bindAll() {
        bindPhaseChips()
        val conceptPhase = selected <= 2
        findViewById<View>(R.id.rowLoadPairTop).visibility = if (conceptPhase) View.VISIBLE else View.GONE
        findViewById<View>(R.id.layoutPhase3).visibility = if (selected >= 3) View.VISIBLE else View.GONE
        caseTimeStep.root.visibility = if (selected == 3) View.VISIBLE else View.GONE
        casePerHourStep.root.visibility = if (selected >= 3) View.VISIBLE else View.GONE
        examShareStep.root.visibility = if (selected == 4) View.VISIBLE else View.GONE
        findViewById<View>(R.id.cardPhase4).visibility = if (selected == 4) View.VISIBLE else View.GONE
        if (selected == 4) bindPhase4Note()
        findViewById<View>(R.id.cardForecast).visibility = if (selected <= 3) View.VISIBLE else View.GONE
        // 목표는 페이즈가 정한다(1페이즈 달성도, 2페이즈 안정도). 따로 고르는 항목은 없다.
        findViewById<TextView>(R.id.tvForecastTitle).text = when (selected) {
            1 -> "달성도 ${PhaseStore.GATE_ACHIEVE}% 도달 예상"
            2 -> "안정도 ${PhaseStore.GATE_STABLE}% 도달 예상"
            else -> "사례 안정도 ${PhaseStore.GATE_CASE}% 도달 예상"
        }
        val n = StudyLoadStore.cardsPerHalfFor(this, selected)
        findViewById<TextView>(R.id.tvCardsPerHalf).text = "${n}장"
        val box = findViewById<LinearLayout>(R.id.layoutLoadDays)
        for (i in 0 until box.childCount) {
            val row = box.getChildAt(i)
            val dow = row.tag as? Int ?: continue
            bindRow(row, dow)
        }
        bindForecastSteppers()
        bindPhase3Steppers()
        bindSummary()
    }

    private fun setStepEnabled(tv: TextView, on: Boolean) {
        tv.isEnabled = on
        tv.alpha = if (on) 1f else 0.35f
    }

    private fun bindPhase3Steppers() {
        val ratio = StudyLoadStore.caseRatio(this)
        caseTimeStep.value.text = "${ratio}%"
        caseTimeStep.hint.text =
            "그날 공부시간 중 사례에 쓰는 비율입니다(5% 단위). 나머지 ${100 - ratio}%가 퀘스트 인출 시간입니다."
        setStepEnabled(caseTimeStep.minus, ratio > 0)
        setStepEnabled(caseTimeStep.plus, ratio < 100)

        val perHour = StudyLoadStore.casePerHour(this)
        casePerHourStep.value.text = "${perHour}문제"
        casePerHourStep.hint.text =
            "1시간 기준입니다. 사례 시간이 30분이면 ${(30 * perHour + 30) / 60}문제이며, 소수는 반올림합니다."
        val phIdx = StudyLoadStore.CASE_PER_HOURS.indexOf(perHour)
        setStepEnabled(casePerHourStep.minus, phIdx > 0)
        setStepEnabled(casePerHourStep.plus, phIdx in 0 until StudyLoadStore.CASE_PER_HOURS.lastIndex)

        val share = StudyLoadStore.examCaseShare(this)
        examShareStep.value.text = "${share}%"
        examShareStep.hint.text =
            "4페이즈 퀘스트 시간 중 사례 복습에 쓰는 최대 비율입니다. 사례 한 문제는 인출 ${StudyLoadStore.caseEquivCards(this)}장 분량으로 보고, 사례가 늘면 인출 유지가 그만큼 줄어 총 시간은 그대로입니다."
        val shareIdx = StudyLoadStore.EXAM_CASE_SHARES.indexOf(share)
        setStepEnabled(examShareStep.minus, shareIdx > 0)
        setStepEnabled(examShareStep.plus, shareIdx in 0 until StudyLoadStore.EXAM_CASE_SHARES.lastIndex)

        val perHalf = StudyLoadStore.questPerHalf(this)
        questPerHalfStep.value.text = "${perHalf}장"
        questPerHalfStep.hint.text =
            "한 장에 약 ${String.format("%.1f", 30f / perHalf)}분 기준입니다. 퀘스트 인출 시간 30분마다 이만큼 나옵니다. (${StudyLoadStore.QUEST_PER_HALF_MIN}~${StudyLoadStore.QUEST_PER_HALF_MAX}장)"
        setStepEnabled(questPerHalfStep.minus, perHalf > StudyLoadStore.QUEST_PER_HALF_MIN)
        setStepEnabled(questPerHalfStep.plus, perHalf < StudyLoadStore.QUEST_PER_HALF_MAX)
    }

    private fun bindForecastSteppers() {
        val pct = StudyLoadStore.complyPct(this)
        findViewById<TextView>(R.id.tvLoadComply).text = "${pct}%"
        val pctIdx = StudyLoadStore.COMPLY_PCTS.indexOf(pct)
        setStepperEnabled(R.id.btnComplyMinus, pctIdx > 0)
        setStepperEnabled(R.id.btnComplyPlus, pctIdx in 0 until StudyLoadStore.COMPLY_PCTS.lastIndex)
        val neu = StudyLoadStore.newPerDay(this)
        findViewById<TextView>(R.id.tvNewPerDay).text =
            if (neu == 0) "0장 · 복습만" else "${neu}장"
        val nIdx = StudyLoadStore.NEW_PER_DAYS.indexOf(neu)
        setStepperEnabled(R.id.btnNewMinus, nIdx > 0)
        setStepperEnabled(R.id.btnNewPlus, nIdx in 0 until StudyLoadStore.NEW_PER_DAYS.lastIndex)
    }

    private fun setStepperEnabled(id: Int, on: Boolean) {
        setStepEnabled(findViewById(id), on)
    }

    private fun bindRow(row: View, dow: Int) {
        val rest = StudyLoadStore.isRest(this, dow)
        val chk = row.findViewById<CheckBox>(R.id.chkLoadRest)
        if (chk.isChecked != rest) chk.isChecked = rest
        val minutes = StudyLoadStore.minutesFor(this, dow)
        row.findViewById<TextView>(R.id.tvLoadMinutes).text =
            if (rest) "휴식" else StudyLoadStore.formatMinutes(minutes)
        val canEdit = !rest
        row.findViewById<TextView>(R.id.btnLoadMinus).isEnabled = canEdit && minutes > 0
        row.findViewById<TextView>(R.id.btnLoadPlus).isEnabled =
            canEdit && minutes < StudyLoadStore.MAX_MIN
        val alpha = if (canEdit) 1f else 0.35f
        row.findViewById<TextView>(R.id.btnLoadMinus).alpha = alpha
        row.findViewById<TextView>(R.id.btnLoadPlus).alpha = alpha
        row.findViewById<TextView>(R.id.tvLoadMinutes).alpha = if (rest) 0.55f else 1f
    }

    private fun bindSummary() {
        val tv = findViewById<TextView>(R.id.tvLoadForecast)
        if (selected == 3) {
            tv.text = phase3Summary()
            return
        }
        if (selected >= 4) return
        val f = StudyLoadStore.forecast(this, selected)
        val week = if (f.weekPlan == f.weekEffective) {
            "주 인출 ${f.weekPlan}장"
        } else {
            "주 인출 계획 ${f.weekPlan}장  ·  이행 ${f.weekEffective}장"
        }
        val goal = if (f.stable) {
            "전 주제 ${f.topics}장 중 ${f.need}장을 안정권(암기 4칸)으로"
        } else {
            "전 주제 ${f.topics}장 중 ${f.need}장을 ${f.target}회 이상"
        }
        val unit = if (f.stable) "잘 떠올림 ${f.remaining}회 필요 (모두 잘 떠올린다고 가정)" else "남은 ${f.remaining}회"
        val body = when {
            f.topics <= 0 -> "인출할 주제가 없습니다"
            f.alreadyDone ->
                "$week\n$goal\n이미 목표에 도달했습니다"
            f.days == null || f.doneAt == null ->
                "$week\n$goal  ·  $unit\n공부하는 요일이 없어 날짜를 계산할 수 없습니다"
            else ->
                "$week\n$goal  ·  $unit\n약 ${f.days}일  ·  ${DateFormatters.dateOnly(f.doneAt)}"
        }
        tv.text = body + examNoteFor(f.days)
    }

    private fun bindPhase4Note() {
        val dow = StudyLoadStore.dowAt()
        val total = StudyLoadStore.minutesFor(this, dow)
        val periods = StudyLoadStore.examPeriodsFor(this, dow)
        val left = StudyLoadStore.examLeftoverMinutes(this, dow)
        fun t(min: Int) = if (min <= 0) "0분" else StudyLoadStore.formatMinutes(min)
        val today = when {
            total <= 0 -> "오늘(${StudyLoadStore.weekdayLabel(dow)})은 휴식일입니다"
            else -> {
                val exam = when (periods) {
                    0 -> "모의고사 없음 (2시간 미만)"
                    1 -> "모의고사 1교시분 (한 교시만, 전날과 번갈아)"
                    else -> "모의고사 1·2교시"
                }
                "오늘(${StudyLoadStore.weekdayLabel(dow)})  공부 ${t(total)}\n$exam\n" +
                    "퀘스트 ${t(left)}  ·  인출 ${StudyLoadStore.examQuestCardsFor(this, dow)}장 분량" +
                    "\n그중 사례 복습은 최대 ${StudyLoadStore.examCaseCapFor(this, dow)}문제 (약했던 사례가 있을 때만)"
            }
        }
        findViewById<TextView>(R.id.tvPhase4Note).text =
            "4페이즈는 모의고사를 교시 단위로 반복합니다. 공부시간을 2시간 단위로 나눠 버림해서 한 교시(2시간)가 안 되면 모의고사 없이 퀘스트만, 2시간 이상이면 한 교시(전날과 번갈아), 4시간 이상이면 1·2교시를 모두 봅니다. 남는 시간은 퀘스트 인출입니다(인출 유지와 사례 복습).\n\n$today"
    }

    private fun phase3Summary(): String {
        val dow = StudyLoadStore.dowAt()
        val day = StudyLoadStore.weekdayLabel(dow)
        val total = StudyLoadStore.minutesFor(this, dow)
        val caseMin = StudyLoadStore.caseMinutesFor(this, dow)
        val questMin = StudyLoadStore.questMinutesFor(this, dow)
        fun t(min: Int) = if (min <= 0) "0분" else StudyLoadStore.formatMinutes(min)
        val today = if (total <= 0) {
            "오늘($day)은 휴식일입니다"
        } else {
            "오늘($day)  공부 ${t(total)}\n" +
                "사례 ${t(caseMin)}  ·  ${StudyLoadStore.caseCountFor(this, dow)}문제\n" +
                "퀘스트 인출 ${t(questMin)}  ·  ${StudyLoadStore.questCardsFor(this, dow)}장"
        }
        val weekQuest = StudyLoadStore.weekPlannedCards(this, 3)
        val weekCase = StudyLoadStore.weekCaseCount(this)
        val f = StudyLoadStore.caseForecast(this)
        val goal = "사례 ${f.total}문제 중 ${f.needCases}문제를 연속 ${RecallStore.CASE_STABLE_STREAK}번 잘 떠올림 (${PhaseStore.GATE_CASE}%)"
        val forecast = when {
            f.total <= 0 -> "사례 문제가 없습니다"
            f.alreadyDone -> "$goal\n이미 목표에 도달했습니다"
            f.days == null || f.doneAt == null ->
                "$goal  ·  남은 ${f.remaining}회\n사례 문제가 없어 날짜를 계산할 수 없습니다"
            else -> "$goal  ·  남은 ${f.remaining}회\n약 ${f.days}일  ·  ${DateFormatters.dateOnly(f.doneAt)}" + examNoteFor(f.days)
        }
        return "$today\n\n주  사례 ${weekCase}문제  ·  퀘스트 인출 ${weekQuest}장\n\n$forecast"
    }

    private fun examNoteFor(days: Int?): String {
        if (days == null) return ""
        val d2 = AppPrefs.getExam2DateMillis(this)
        if (!DdayCalculator.isUpcoming(d2)) return ""
        val left = DdayCalculator.daysUntil(d2)
        return if (days <= left) {
            "\n2차 시험(D-$left)까지 가능합니다"
        } else {
            "\n2차 시험(D-$left)보다 약 ${days - left}일 늦습니다"
        }
    }
}
