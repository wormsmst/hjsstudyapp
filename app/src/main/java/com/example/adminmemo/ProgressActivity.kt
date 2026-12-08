package com.example.adminmemo

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.Toast
import android.content.res.ColorStateList
import android.widget.LinearLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat

class ProgressActivity : BaseActivity() {

    private var weekShift = 0
    private var trophySig = ""

    private companion object {
        val TIERS = listOf("bronze", "silver", "gold", "platinum", "diamond")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_progress)
        findViewById<TextView>(R.id.btnWeekOlder).setOnClickListener {
            if (weekShift >= StudyWeekStore.MAX_SHIFT) return@setOnClickListener
            weekShift = (weekShift + StudyWeekStore.STEP).coerceAtMost(StudyWeekStore.MAX_SHIFT)
            bindWeeks()
        }
        findViewById<TextView>(R.id.btnWeekNewer).setOnClickListener {
            if (weekShift <= 0) return@setOnClickListener
            weekShift = (weekShift - StudyWeekStore.STEP).coerceAtLeast(0)
            bindWeeks()
        }
        bind()
    }

    override fun onResume() {
        super.onResume()
        if (FirebaseSyncManager.isSignedIn()) {
            FirebaseSyncManager.syncProgressNow(this) { _, _ ->
                runOnUiThread { bind() }
            }
        } else {
            bind()
        }
    }

    private fun bind() {
        findViewById<TextView>(R.id.tvProgressUnseenPace).text =
            StudyProgressStore.unseenLoadLine(this)
        bindShareLegend()
        bindTrophies()
        val box = findViewById<LinearLayout>(R.id.layoutSubjectBars)
        box.removeAllViews()
        StudyProgressStore.subjectBars(this).forEach { bar ->
            box.addView(makeBar(bar))
        }
        bindWeeks()
    }

    private fun bindTrophies() {
        val host = findViewById<LinearLayout>(R.id.layoutTrophies)
        val d = resources.displayMetrics.density
        val snap = StudyProgressStore.mastery(this)
        val run = StudyWeekStore.studyStreakRun(this)
        TrophyStore.evaluate(this, snap.fillPct, snap.stable, run)
        val progress = TrophyStore.progress(this, snap.fillPct, snap.stable, run)
        findViewById<TextView>(R.id.tvTrophyHead).text =
            "트로피  ${TrophyStore.count(this)} / ${TrophyStore.all.size}"
        // onCreate·onResume·동기화 뒤에 연달아 불리므로, 달라진 게 없으면 다시 그리지 않는다(깜빡임·스크롤 초기화 방지).
        val sig = progress.joinToString("|") { "${it.group}:${it.now}" } + "#${TrophyStore.count(this)}"
        if (sig == trophySig && host.childCount > 0) return
        trophySig = sig
        host.removeAllViews()
        // 종류 카드를 2×2로: 한 줄에 두 장씩, 카드 가로폭은 절반.
        progress.chunked(2).forEach { pair ->
            val line = LinearLayout(this)
            line.orientation = LinearLayout.HORIZONTAL
            val llp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            llp.bottomMargin = (8 * d).toInt()
            line.layoutParams = llp
            pair.forEachIndexed { i, pr ->
                val card = makeTrophyCard(pr, d)
                val clp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                if (i == 0 && pair.size > 1) clp.marginEnd = (4 * d).toInt()
                if (i == 1) clp.marginStart = (4 * d).toInt()
                card.layoutParams = clp
                line.addView(card)
            }
            if (pair.size == 1) {
                val blank = View(this)
                blank.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                line.addView(blank)
            }
            host.addView(line)
        }
    }

    private fun makeTrophyCard(pr: TrophyStore.Progress, d: Float): CardView {
        val cv = CardView(this)
        // 가로폭·높이는 호출하는 쪽(2×2 줄)에서 정한다.
        cv.radius = 16 * d
        cv.cardElevation = 1 * d
        cv.setCardBackgroundColor(ContextCompat.getColor(this, R.color.bg_card))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val pad = (12 * d).toInt()
        col.setPadding(pad, pad, pad, pad)

        // 폭이 절반이라 제목 아래에 안내를 둔다.
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        val title = TextView(this)
        title.text = pr.group.title
        title.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        title.textSize = 15f
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)
        title.maxLines = 1
        val hint = TextView(this)
        val next = pr.next
        hint.text = if (next == null) {
            "모두 모았습니다"
        } else {
            "다음까지 ${next.need - pr.now}${pr.group.unit}"
        }
        hint.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
        hint.textSize = 12f
        head.addView(title)
        head.addView(hint)

        col.addView(head)
        // 종류마다 한 줄. 좌우로 밀어 보고, 처음에는 다음 목표가 보이는 위치로 맞춘다.
        val chipW = resources.getDimensionPixelSize(R.dimen.trophy_size)
        val gap = resources.getDimensionPixelSize(R.dimen.trophy_gap)
        val step = chipW + gap
        val scroll = HorizontalScrollView(this)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        val slp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        slp.topMargin = (10 * d).toInt()
        scroll.layoutParams = slp
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        pr.trophies.forEach { t -> row.addView(makeTrophyChip(t, pr, d, chipW, gap)) }
        scroll.addView(row)
        col.addView(scroll)
        val nextIndex = pr.trophies.indexOfFirst { it.need > pr.now }
            .let { if (it < 0) pr.trophies.size else it }
        // 첫 그리기 전에 위치를 맞춘다. post로 하면 한 프레임 보인 뒤 튄다.
        val target = ((nextIndex - 1) * step).coerceAtLeast(0)
        if (target > 0) {
            scroll.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (scroll.width == 0 || row.width == 0) return true
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    scroll.scrollTo(target, 0)
                    return true
                }
            })
        }
        cv.addView(col)
        return cv
    }

    /** 종류별 그림. 종류 안에서 앞쪽부터 동·은·금·백금·다이아 5등급으로 나눠 붙인다. 그림이 없으면 0. */
    private fun trophyArt(t: TrophyStore.Trophy, pr: TrophyStore.Progress): Int {
        val index = pr.trophies.indexOf(t)
        if (index < 0) return 0
        val tier = (index * TIERS.size / pr.trophies.size).coerceAtMost(TIERS.size - 1)
        val name = "${t.group.name.lowercase(java.util.Locale.US)}_${tier + 1}_${TIERS[tier]}"
        return resources.getIdentifier(name, "drawable", packageName)
    }

    private fun makeTrophyChip(t: TrophyStore.Trophy, pr: TrophyStore.Progress, d: Float, widthPx: Int, gapPx: Int): View {
        val at = TrophyStore.earnedAt(this, t)
        val got = at != null
        val chip = LinearLayout(this)
        chip.orientation = LinearLayout.VERTICAL
        chip.gravity = Gravity.CENTER_HORIZONTAL
        chip.layoutParams = LinearLayout.LayoutParams(widthPx, LinearLayout.LayoutParams.WRAP_CONTENT)
            .also { it.marginEnd = gapPx }

        val icon = ImageView(this)
        val art = trophyArt(t, pr)
        if (art != 0) {
            // 그림이 있으면 얻은 것은 원래 색, 못 얻은 것은 흑백으로 흐리게 보여 준다.
            icon.setImageResource(art)
            if (!got) {
                val gray = android.graphics.ColorMatrix().apply { setSaturation(0f) }
                icon.colorFilter = android.graphics.ColorMatrixColorFilter(gray)
                icon.alpha = 0.35f
            }
            icon.layoutParams = LinearLayout.LayoutParams(widthPx, widthPx)
        } else {
            icon.setImageResource(R.drawable.ic_trophy)
            icon.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (got) R.color.accent else R.color.mem_unseen)
            )
            icon.layoutParams = LinearLayout.LayoutParams((30 * d).toInt(), (30 * d).toInt())
        }

        val label = TextView(this)
        label.text = t.label
        label.textSize = 12f
        label.maxLines = 1
        label.includeFontPadding = false
        label.setTextColor(ContextCompat.getColor(this, if (got) R.color.text_main else R.color.text_sub))
        if (got) label.setTypeface(label.typeface, android.graphics.Typeface.BOLD)
        val llp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        llp.topMargin = (4 * d).toInt()
        label.layoutParams = llp

        chip.addView(icon)
        chip.addView(label)
        chip.setOnClickListener {
            val msg = if (at != null) {
                "${t.title} · ${TrophyStore.dateLabel(at)} 획득"
            } else {
                "${t.title} · ${(t.need - pr.now).coerceAtLeast(0)}${t.group.unit} 남았습니다"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        return chip
    }

    private fun bindWeeks() {
        val box = findViewById<LinearLayout>(R.id.layoutWeekStats)
        box.removeAllViews()
        StudyWeekStore.window(this, weekShift).forEach { stat ->
            box.addView(makeWeekRow(stat))
        }
        val newer = findViewById<TextView>(R.id.btnWeekNewer)
        val older = findViewById<TextView>(R.id.btnWeekOlder)
        val canNewer = weekShift > 0
        val canOlder = weekShift < StudyWeekStore.MAX_SHIFT
        newer.isEnabled = canNewer
        newer.alpha = if (canNewer) 1f else 0.35f
        older.isEnabled = canOlder
        older.alpha = if (canOlder) 1f else 0.35f
    }

    private fun makeWeekRow(stat: WeekStudyStat): CardView {
        val d = resources.displayMetrics.density
        val cv = CardView(this)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = (8 * d).toInt()
        cv.layoutParams = lp
        cv.radius = 16 * d
        cv.cardElevation = 1 * d
        cv.setCardBackgroundColor(ContextCompat.getColor(this, R.color.bg_card))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val pad = (14 * d).toInt()
        col.setPadding(pad, pad, pad, pad)

        val title = TextView(this)
        title.text = if (stat.isCurrent) "${stat.rangeLabel}  이번 주" else stat.rangeLabel
        title.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        title.textSize = 15f
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)

        val meta = TextView(this)
        meta.text = "인출 ${stat.recalled}장  ·  신규 ${stat.news}장  ·  사례 ${stat.cases}회  ·  모의 ${stat.exams}회"
        meta.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
        meta.textSize = 12f
        val mlp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        mlp.topMargin = (4 * d).toInt()
        meta.layoutParams = mlp

        col.addView(title)
        col.addView(meta)
        cv.addView(col)
        return cv
    }

    private fun makeBar(bar: StudyProgressStore.SubjectBar): CardView {
        val d = resources.displayMetrics.density
        val cv = CardView(this)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = (10 * d).toInt()
        cv.layoutParams = lp
        cv.radius = 16 * d
        cv.cardElevation = 1 * d
        cv.setCardBackgroundColor(ContextCompat.getColor(this, R.color.bg_card))
        cv.setOnClickListener {
            startActivity(
                Intent(this, ContentStudyListActivity::class.java)
                    .putExtra(EXTRA_SUBJECT, bar.subject)
            )
        }

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        val pad = (16 * d).toInt()
        col.setPadding(pad, pad, pad, pad)

        val title = TextView(this)
        title.text = bar.subject
        title.setTextColor(ContextCompat.getColor(this, R.color.text_main))
        title.textSize = 15f
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)

        val stack = LinearLayout(this)
        stack.orientation = LinearLayout.HORIZONTAL
        val h = (32 * d).toInt()
        val slp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            h
        )
        slp.topMargin = (10 * d).toInt()
        stack.layoutParams = slp
        stack.weightSum = bar.total.coerceAtLeast(1).toFloat()
        fun seg(n: Int, color: Int) {
            if (n <= 0) return
            val cell = FrameLayout(this)
            cell.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, n.toFloat())
            cell.setBackgroundColor(ContextCompat.getColor(this, color))
            val pct = bar.share(n)
            if (pct > 0) {
                val tv = TextView(this)
                tv.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                tv.gravity = Gravity.CENTER
                tv.includeFontPadding = false
                tv.maxLines = 1
                tv.text = "$pct%"
                tv.textSize = 12f
                tv.setTextColor(ContextCompat.getColor(this, R.color.badge_text))
                cell.addView(tv)
            }
            stack.addView(cell)
        }
        if (bar.total == 0) {
            val v = View(this)
            v.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            v.setBackgroundColor(ContextCompat.getColor(this, R.color.mem_unseen))
            stack.addView(v)
        } else {
            seg(bar.master, R.color.mem_master)
            seg(bar.mid, R.color.mem_mid)
            seg(bar.weak, R.color.mem_weak)
            seg(bar.unseen, R.color.mem_unseen)
        }
        col.addView(title)
        col.addView(stack)
        cv.addView(col)
        return cv
    }

    private fun colorChip(color: Int, d: Float): View {
        val v = View(this)
        val size = (12 * d).toInt()
        v.layoutParams = LinearLayout.LayoutParams(size, size)
        val g = GradientDrawable()
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = 3 * d
        g.setColor(ContextCompat.getColor(this, color))
        v.background = g
        return v
    }

    private fun bindShareLegend() {
        val host = findViewById<LinearLayout>(R.id.layoutShareLegend)
        if (host.childCount > 0) return
        host.orientation = LinearLayout.VERTICAL
        val d = resources.displayMetrics.density
        val items = listOf(
            R.color.mem_master to "잘 됨",
            R.color.mem_mid to "보통",
            R.color.mem_weak to "약함",
            R.color.mem_unseen to "아직 안 함"
        )
        items.chunked(2).forEach { pair ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            pair.forEach { (color, label) ->
                val chip = colorChip(color, d)
                (chip.layoutParams as LinearLayout.LayoutParams).marginEnd = (6 * d).toInt()
                val tv = TextView(this)
                tv.text = label
                tv.textSize = 12f
                tv.setTextColor(ContextCompat.getColor(this, R.color.text_sub))
                val tlp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                tlp.marginEnd = (16 * d).toInt()
                tv.layoutParams = tlp
                row.addView(chip)
                row.addView(tv)
            }
            host.addView(row)
        }
    }
}
