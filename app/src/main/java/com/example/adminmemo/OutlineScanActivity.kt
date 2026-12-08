package com.example.adminmemo

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import kotlin.math.abs

class OutlineScanActivity : BaseActivity() {

    companion object {
        private const val SCAN_MAX_LEVEL = 1
        private const val SCAN_MS = 10L * 60L * 1000L
        private val SCAN_MAJOR_COLORS = intArrayOf(
            R.color.scan_major_1,
            R.color.scan_major_2,
            R.color.scan_major_3,
            R.color.scan_major_4,
            R.color.scan_major_5,
            R.color.scan_major_6,
            R.color.scan_major_7
        )
        private val SCAN_MAJOR_ACCENTS = intArrayOf(
            R.color.scan_major_1_accent,
            R.color.scan_major_2_accent,
            R.color.scan_major_3_accent,
            R.color.scan_major_4_accent,
            R.color.scan_major_5_accent,
            R.color.scan_major_6_accent,
            R.color.scan_major_7_accent
        )
    }

    private var queue: List<Card> = emptyList()
    private var index = 0
    private var startedAt = 0L
    private var started = false
    private var userStepped = false
    private var listening = false
    private var swipeLocked = false
    private var swipeOnButtons = false
    private var turning = false
    private var downX = 0f
    private var downY = 0f
    private var velocityTracker: VelocityTracker? = null
    private var slideBmp: Bitmap? = null
    private var dragPeekDir = 0
    private val turnEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val onCloudProgress = {
        runOnUiThread {
            if (!started || isDestroyed || userStepped || swipeLocked || turning) return@runOnUiThread
            val before = index
            adoptCloudIfAhead()
            if (index != before) showCard()
        }
    }
    private val tick = Handler(Looper.getMainLooper())
    private val tickRun = object : Runnable {
        override fun run() {
            bindProgress()
            tick.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirebaseSyncManager.isSignedIn()) {
            FirebaseSyncManager.syncProgressNow(this) { _, _ ->
                runOnUiThread {
                    if (!isDestroyed) begin()
                }
            }
        } else {
            begin()
        }
    }

    private fun begin() {
        if (started) return
        started = true
        queue = loadQueue()
        if (queue.isEmpty()) {
            Toast.makeText(this, "훑을 장이 없습니다", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        setContentView(R.layout.activity_outline_scan)
        confirmLeaveOnBack("빠른 훑기를 그만두시겠습니까? 다음에 이어서 넘길 수 있습니다.") {
            index < queue.size
        }
        findViewById<View>(R.id.btnScanPrev).setOnClickListener { turnPage(-1) }
        findViewById<View>(R.id.btnScanNext).setOnClickListener { turnPage(1) }
        showCard()
        listenCloud(true)
        tick.removeCallbacks(tickRun)
        tick.post(tickRun)
    }

    override fun onResume() {
        super.onResume()
        if (!started) return
        listenCloud(true)
        tick.removeCallbacks(tickRun)
        tick.post(tickRun)
    }

    override fun onPause() {
        listenCloud(false)
        tick.removeCallbacks(tickRun)
        recycleScanVelocity()
        if (started) resetScanSlide()
        super.onPause()
    }

    private fun listenCloud(on: Boolean) {
        if (on) {
            if (listening) return
            FirebaseSyncManager.addUiListener(onCloudProgress)
            listening = true
        } else if (listening) {
            FirebaseSyncManager.removeUiListener(onCloudProgress)
            listening = false
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!started) return
        resetScanSlide()
        bindCoach(R.id.tvScanCoach, "scan", CoachHints.SCAN)
        bindHeadings()
        bindButtons()
        bindProgress()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) bumpKeepScreen()
        if (!started || turning) return super.dispatchTouchEvent(ev)
        val content = findViewById<View?>(R.id.layoutScanContent)
            ?: return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeLocked = false
                swipeOnButtons = touchOnScanButtons(ev)
                downX = ev.x
                downY = ev.y
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swipeOnButtons) {
                    velocityTracker?.addMovement(ev)
                    if (!swipeLocked) {
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        val slop = ViewConfiguration.get(this).scaledTouchSlop
                        if (abs(dx) > slop && abs(dx) > abs(dy) * 1.15f) {
                            swipeLocked = true
                            val cancel = MotionEvent.obtain(ev)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            captureScanSlide(content)
                        }
                    }
                    if (swipeLocked) {
                        applyScanDrag(content, ev.x - downX)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocityTracker?.addMovement(ev)
                if (swipeLocked) {
                    if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                        restoreScanDrag(content)
                    } else {
                        settleScanSwipe(content)
                    }
                    swipeLocked = false
                    recycleScanVelocity()
                    return true
                }
                recycleScanVelocity()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun loadQueue(): List<Card> {
        val subject = intent.getStringExtra(EXTRA_SUBJECT).orEmpty()
        val live = scanQueue(this, subject)
        if (live.isEmpty()) return emptyList()
        val snap = OutlineScanSessionStore.load(this)
        val same = snap != null &&
            OutlineScanSessionStore.unfinished(snap) &&
            OutlineScanSessionStore.isToday(snap) &&
            canonicalizeSubject(snap.subject) == canonicalizeSubject(subject)
        if (same && snap != null) {
            val currentId = snap.queueIds.getOrNull(snap.index)
            index = live.indexOfFirst { it.id == currentId }.let { if (it >= 0) it else 0 }
            startedAt = if (snap.startedAt > 0L) snap.startedAt else System.currentTimeMillis()
            return live
        }
        index = 0
        startedAt = System.currentTimeMillis()
        return live
    }

    private fun adoptCloudIfAhead() {
        if (userStepped) return
        val cur = OutlineScanSessionStore.load(this) ?: return
        if (!OutlineScanSessionStore.unfinished(cur) || !OutlineScanSessionStore.isToday(cur)) return
        val subject = queue.getOrNull(index)?.subject
            ?: intent.getStringExtra(EXTRA_SUBJECT).orEmpty()
        if (canonicalizeSubject(cur.subject) != canonicalizeSubject(subject)) return
        if (cur.index <= index) return
        index = cur.index.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        if (cur.startedAt > 0L) startedAt = cur.startedAt
    }

    private fun saveScan() {
        if (queue.isEmpty()) return
        val card = queue.getOrNull(index)
        OutlineScanSessionStore.save(
            this,
            OutlineScanSnap(
                subject = card?.subject ?: intent.getStringExtra(EXTRA_SUBJECT).orEmpty(),
                queueIds = queue.map { it.id },
                index = index.coerceIn(0, (queue.size - 1).coerceAtLeast(0)),
                startedAt = startedAt,
                date = TodayTtsStore.todayKey(),
                finished = index >= queue.size
            )
        )
    }

    private fun showCard() {
        adoptCloudIfAhead()
        val card = queue.getOrNull(index) ?: run {
            OutlineScanSessionStore.markFinished(this)
            Toast.makeText(this, "이 과목 목차를 한 바퀴 훑었습니다", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        saveScan()
        bindCardVisuals(card)
        bindButtons()
        bindProgress()
    }

    private fun bindCardVisuals(card: Card) {
        findViewById<TextView>(R.id.tvScanSubject).text = canonicalizeSubject(card.subject)
        findViewById<TextView>(R.id.tvScanTitle).text = card.topicTitle.ifBlank { card.title }
        bindCoach(R.id.tvScanCoach, "scan", CoachHints.SCAN)
        bindHeadings(card)
        findViewById<NestedScrollView>(R.id.scrollScanLines).scrollTo(0, 0)
    }

    private fun bindProgress() {
        val tv = findViewById<TextView>(R.id.tvScanProgress) ?: return
        val n = queue.size.coerceAtLeast(1)
        val pos = (index + 1).coerceIn(1, n)
        val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
        val remain = SCAN_MS - elapsed
        val clock = if (remain > 0L) {
            val sec = (remain / 1000L).toInt()
            "남은 ${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
        } else {
            "10분+"
        }
        tv.text = "$pos / $n  ·  $clock"
    }

    private fun bindHeadings() {
        val card = queue.getOrNull(index) ?: return
        bindHeadings(card)
    }

    private fun bindHeadings(card: Card) {
        val box = findViewById<LinearLayout>(R.id.layoutScanLines)
        box.removeAllViews()
        val lines = outlineScanLines(parseOutline(card.back), SCAN_MAX_LEVEL)
        val d = resources.displayMetrics.density
        if (lines.isEmpty()) {
            bindTitleTile(0)
            box.addView(
                majorCard(
                    listOf(
                        headingView(
                            "이 장은 목차 번호가 없습니다. 제목만 보고 넘기세요.",
                            0,
                            d,
                            firstInGroup = true,
                            muted = true
                        )
                    ),
                    0,
                    d,
                    first = true
                )
            )
            return
        }
        val groups = scanMajorGroups(lines)
        bindTitleTile(groups.size)
        addMajorCards(box, groups, d)
    }

    private fun bindTitleTile(majorCount: Int) {
        val tile = findViewById<CardView>(R.id.cardScanTitle)
        val colorRes = if (majorCount <= 0) {
            R.color.tile_outline
        } else {
            SCAN_MAJOR_COLORS[(majorCount - 1) % SCAN_MAJOR_COLORS.size]
        }
        tile.setCardBackgroundColor(ContextCompat.getColor(this, colorRes))
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val subject = findViewById<TextView>(R.id.tvScanSubject)
        val title = findViewById<TextView>(R.id.tvScanTitle)
        if (majorCount > 0 && night) {
            subject.setTextColor(ContextCompat.getColor(this, R.color.scan_ink_sub))
            title.setTextColor(ContextCompat.getColor(this, R.color.scan_ink))
        } else {
            val ink = ContextCompat.getColor(this, R.color.text_on_tile)
            subject.setTextColor(ink)
            title.setTextColor(ink)
        }
    }

    private fun addMajorCards(
        box: LinearLayout,
        groups: List<List<OutlineScanLine>>,
        d: Float
    ) {
        val twoCol = isLandscape() &&
            resources.configuration.smallestScreenWidthDp >= 600 &&
            groups.size >= 2
        if (!twoCol) {
            groups.forEachIndexed { i, group ->
                box.addView(majorCard(headingKids(group, d), i, d, first = i == 0))
            }
            return
        }
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        val right = LinearLayout(this)
        right.orientation = LinearLayout.VERTICAL
        val lpL = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val lpR = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lpR.marginStart = (10 * d).toInt()
        left.layoutParams = lpL
        right.layoutParams = lpR
        row.addView(left)
        row.addView(right)
        box.addView(row)
        val leftCount = (groups.size + 1) / 2
        groups.forEachIndexed { i, group ->
            val col = if (i < leftCount) left else right
            col.addView(
                majorCard(headingKids(group, d), i, d, first = col.childCount == 0)
            )
        }
    }

    private fun headingKids(group: List<OutlineScanLine>, d: Float): List<View> =
        group.mapIndexed { j, line ->
            headingView(line.text, line.level, d, firstInGroup = j == 0)
        }

    private fun scanMajorGroups(lines: List<OutlineScanLine>): List<List<OutlineScanLine>> {
        val out = mutableListOf<MutableList<OutlineScanLine>>()
        lines.forEach { line ->
            if (line.level == 0 || out.isEmpty()) {
                out.add(mutableListOf(line))
            } else {
                out.last().add(line)
            }
        }
        return out
    }

    private fun majorCard(
        kids: List<View>,
        colorIndex: Int,
        d: Float,
        first: Boolean
    ): CardView {
        val card = CardView(this)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = ((if (first) 0 else 10) * d).toInt()
        card.layoutParams = lp
        card.radius = 16 * d
        card.cardElevation = 0f
        val tone = colorIndex % SCAN_MAJOR_COLORS.size
        card.setCardBackgroundColor(ContextCompat.getColor(this, SCAN_MAJOR_COLORS[tone]))
        card.clipToOutline = true
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        val stripe = View(this)
        stripe.layoutParams = LinearLayout.LayoutParams(
            (8 * d).toInt(),
            LinearLayout.LayoutParams.MATCH_PARENT
        )
        stripe.setBackgroundColor(ContextCompat.getColor(this, SCAN_MAJOR_ACCENTS[tone]))
        val inner = LinearLayout(this)
        inner.orientation = LinearLayout.VERTICAL
        inner.layoutParams = LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            1f
        )
        val pad = (14 * d).toInt()
        inner.setPadding((12 * d).toInt(), pad, pad, pad)
        kids.forEach { inner.addView(it) }
        row.addView(stripe)
        row.addView(inner)
        card.addView(row)
        inner.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val h = v.height
            val lp = stripe.layoutParams
            if (h > 0 && lp.height != h) {
                lp.height = h
                stripe.layoutParams = lp
            }
        }
        return card
    }

    private fun headingView(
        text: String,
        level: Int,
        d: Float,
        firstInGroup: Boolean = false,
        muted: Boolean = false
    ): TextView {
        val tv = TextView(this)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = if (firstInGroup) 0 else (5 * d).toInt()
        tv.layoutParams = lp
        tv.text = text
        val sub = level != 0 || muted
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val ink = if (night) {
            if (sub) R.color.scan_ink_sub else R.color.scan_ink
        } else {
            if (sub) R.color.text_sub else R.color.text_main
        }
        tv.setTextColor(ContextCompat.getColor(this, ink))
        tv.textSize = if (level == 0) 18f else 14f
        tv.setTypeface(tv.typeface, if (level == 0 && !muted) Typeface.BOLD else Typeface.NORMAL)
        tv.setPadding(((if (level == 0) 2 else 10) * d).toInt(), 0, 0, 0)
        tv.includeFontPadding = false
        tv.setLineSpacing(0f, 1.15f)
        return tv
    }

    private fun bindButtons() {
        val land = isLandscape()
        val phonePort = !land && resources.configuration.smallestScreenWidthDp < 600
        val floor = resources.getDimensionPixelSize(R.dimen.btn_min_height)
        val h = when {
            land -> resources.getDimensionPixelSize(R.dimen.btn_pair_height)
            phonePort -> resources.getDimensionPixelSize(R.dimen.recall_phone_port_btn_height)
            else -> floor
        }
        val d = resources.displayMetrics.density
        val padV = (8 * d).toInt()
        val last = index >= queue.size - 1
        val prev = findViewById<MaterialButton>(R.id.btnScanPrev)
        val next = findViewById<MaterialButton>(R.id.btnScanNext)
        prev.visibility = if (index == 0) View.GONE else View.VISIBLE
        next.text = if (last) "훑기 끝" else "다음 장"
        val nextLp = next.layoutParams as LinearLayout.LayoutParams
        nextLp.marginStart = if (index == 0) 0 else (8 * d).toInt()
        next.layoutParams = nextLp
        listOf(prev, next).forEach { btn ->
            btn.insetTop = 0
            btn.insetBottom = 0
            btn.includeFontPadding = false
            btn.gravity = Gravity.CENTER
            btn.minHeight = h
            btn.minimumHeight = h
            btn.isSingleLine = false
            btn.maxLines = 2
            btn.textSize = if (land) 15f else 14f
            btn.setPaddingRelative(btn.paddingStart, padV, btn.paddingEnd, padV)
            val lp = btn.layoutParams as LinearLayout.LayoutParams
            lp.height = h
            btn.layoutParams = lp
        }
    }

    private fun prevCard() {
        if (index <= 0) return
        userStepped = true
        index--
        showCard()
    }

    private fun nextCard() {
        userStepped = true
        index++
        showCard()
    }

    private fun turnPage(dir: Int) {
        if (turning) return
        if (dir < 0 && index <= 0) return
        val content = findViewById<View?>(R.id.layoutScanContent) ?: run {
            if (dir < 0) prevCard() else nextCard()
            return
        }
        if (queue.getOrNull(index + dir) == null || !captureScanSlide(content)) {
            if (dir < 0) prevCard() else nextCard()
            return
        }
        startScanTurn(dir, content, fromDrag = false)
    }

    private fun settleScanSwipe(content: View) {
        val overlay = findViewById<ImageView>(R.id.imgScanSlide)
        val w = scanPagerWidth()
        val dx = if (overlay.visibility == View.VISIBLE) overlay.translationX else content.translationX
        val vx = velocityTracker?.run {
            computeCurrentVelocity(1000)
            xVelocity
        } ?: 0f
        val min = (48f * resources.displayMetrics.density).coerceAtMost(w * 0.22f)
        val dir = when {
            dx < -min || vx < -480f -> 1
            (dx > min || vx > 480f) && index > 0 -> -1
            else -> 0
        }
        if (dir == 0) {
            restoreScanDrag(content)
            return
        }
        if (overlay.visibility != View.VISIBLE || queue.getOrNull(index + dir) == null) {
            resetScanSlide()
            if (dir < 0) prevCard() else nextCard()
            return
        }
        startScanTurn(dir, content, fromDrag = true)
    }

    private fun applyScanDrag(content: View, dxRaw: Float) {
        val overlay = findViewById<ImageView>(R.id.imgScanSlide)
        val w = scanPagerWidth()
        var dx = dxRaw
        if (overlay.visibility != View.VISIBLE) {
            if (index <= 0 && dx > 0f) dx *= 0.28f
            content.visibility = View.VISIBLE
            content.translationX = dx
            return
        }
        if (index <= 0 && dx > 0f) {
            dx *= 0.28f
            dragPeekDir = 0
            overlay.translationX = dx
            content.visibility = View.INVISIBLE
            return
        }
        val dir = if (dx < 0f) 1 else -1
        val peek = queue.getOrNull(index + dir)
        if (peek == null) {
            dragPeekDir = 0
            overlay.translationX = dx
            content.visibility = View.VISIBLE
            content.translationX = 0f
            return
        }
        if (dragPeekDir != dir) {
            dragPeekDir = dir
            bindCardVisuals(peek)
            content.visibility = View.VISIBLE
        }
        overlay.translationX = dx
        content.translationX = dx + dir * w
    }

    private fun startScanTurn(dir: Int, content: View, fromDrag: Boolean) {
        turning = true
        val overlay = findViewById<ImageView>(R.id.imgScanSlide)
        val w = scanPagerWidth()
        val from = if (overlay.visibility == View.VISIBLE) overlay.translationX else 0f
        val peek = queue.getOrNull(index + dir)
        val dur = if (fromDrag) 180L else 220L
        overlay.animate().cancel()
        content.animate().cancel()
        if (peek == null) {
            resetScanSlide()
            if (dir < 0) prevCard() else nextCard()
            return
        }
        if (dragPeekDir != dir || content.visibility != View.VISIBLE) {
            bindCardVisuals(peek)
            content.visibility = View.VISIBLE
            content.translationX = from + dir * w
        }
        overlay.animate()
            .translationX(-dir * w)
            .setDuration(dur)
            .setInterpolator(turnEase)
            .withLayer()
            .start()
        content.animate()
            .translationX(0f)
            .setDuration(dur)
            .setInterpolator(turnEase)
            .withLayer()
            .withEndAction {
                if (isDestroyed || isFinishing) return@withEndAction
                userStepped = true
                index += dir
                saveScan()
                bindButtons()
                bindProgress()
                hideScanSlide()
                content.translationX = 0f
                content.visibility = View.VISIBLE
                turning = false
                dragPeekDir = 0
            }
            .start()
    }

    private fun restoreScanDrag(content: View) {
        val overlay = findViewById<ImageView>(R.id.imgScanSlide)
        if (overlay.visibility != View.VISIBLE) {
            turning = true
            content.animate().cancel()
            content.animate()
                .translationX(0f)
                .setDuration(180L)
                .setInterpolator(turnEase)
                .withLayer()
                .withEndAction { turning = false }
                .start()
            return
        }
        turning = true
        queue.getOrNull(index)?.let { bindCardVisuals(it) }
        content.animate().cancel()
        content.translationX = 0f
        content.visibility = View.INVISIBLE
        overlay.animate().cancel()
        overlay.animate()
            .translationX(0f)
            .setDuration(180L)
            .setInterpolator(turnEase)
            .withLayer()
            .withEndAction {
                hideScanSlide()
                content.visibility = View.VISIBLE
                turning = false
                dragPeekDir = 0
            }
            .start()
    }

    private fun captureScanSlide(content: View): Boolean {
        val w = content.width
        val h = content.height
        if (w <= 0 || h <= 0) return false
        val img = findViewById<ImageView>(R.id.imgScanSlide)
        img.animate().cancel()
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            return false
        }
        try {
            content.draw(Canvas(bmp))
        } catch (_: Throwable) {
            bmp.recycle()
            return false
        }
        slideBmp?.recycle()
        slideBmp = bmp
        img.setImageBitmap(bmp)
        img.translationX = content.translationX
        img.visibility = View.VISIBLE
        return true
    }

    private fun hideScanSlide() {
        val img = findViewById<ImageView?>(R.id.imgScanSlide) ?: return
        img.animate().cancel()
        img.visibility = View.GONE
        img.translationX = 0f
        img.setImageDrawable(null)
        slideBmp?.recycle()
        slideBmp = null
    }

    private fun scanPagerWidth(): Float {
        val pager = findViewById<View?>(R.id.layoutScanPager)
        val content = findViewById<View?>(R.id.layoutScanContent)
        return (pager?.width ?: content?.width ?: 1).toFloat().coerceAtLeast(1f)
    }

    private fun resetScanSlide() {
        val content = findViewById<View?>(R.id.layoutScanContent) ?: return
        content.animate().cancel()
        hideScanSlide()
        content.translationX = 0f
        content.visibility = View.VISIBLE
        turning = false
        swipeLocked = false
        dragPeekDir = 0
    }

    private fun touchOnScanButtons(ev: MotionEvent): Boolean {
        val bar = findViewById<View?>(R.id.layoutScanButtons) ?: return false
        val loc = IntArray(2)
        bar.getLocationOnScreen(loc)
        val x = ev.rawX
        val y = ev.rawY
        return x >= loc[0] && x < loc[0] + bar.width &&
            y >= loc[1] && y < loc[1] + bar.height
    }

    private fun recycleScanVelocity() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
