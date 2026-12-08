package com.example.adminmemo

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

class HomeActivity : BaseActivity() {

    private val onFriends = {
        if (!isDestroyed) {
            bindHomeStats()
            alertFriendRequests()
        }
    }
    private var alertedFriendIds: Set<String> = emptySet()
    private val tipHandler = Handler(Looper.getMainLooper())
    private val tipTick = Runnable { refreshHomeHeader(); scheduleTipRefresh() }
    private val tabKeys = listOf("today", "review", "tools")
    private var tabIndex = 0
    private val tabEase = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private var pagerWidth = 0
    private lateinit var gestureDetector: GestureDetector
    private var swipeLocked = false
    private var tileDragging = false
    private var showExamDate = false
    private var downX = 0f
    private var downY = 0f
    private val refreshCloudRun = Runnable {
        if (!isDestroyed) refreshHomeHeader()
    }
    private val onCloudProgress: () -> Unit = {
        tipHandler.removeCallbacks(refreshCloudRun)
        tipHandler.postDelayed(refreshCloudRun, 250)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        gestureDetector = GestureDetector(this, HomeSwipeListener())

        findViewById<View>(R.id.rowHomeStats).setOnClickListener {
            startActivity(Intent(this, FriendActivity::class.java))
        }
        findViewById<CardView>(R.id.cardDday).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<TextView>(R.id.tvDdayMain).setOnClickListener {
            val d2 = AppPrefs.getExam2DateMillis(this)
            if (DdayCalculator.isUpcoming(d2)) {
                showExamDate = !showExamDate
                refreshHomeHeader()
            } else {
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        }
        findViewById<CardView>(R.id.tileRecall).setOnClickListener {
            startActivity(Intent(this, RecallPickActivity::class.java))
        }
        findViewById<CardView>(R.id.tileQuests).setOnClickListener {
            startActivity(Intent(this, QuestActivity::class.java))
        }
        findViewById<CardView>(R.id.tileOutlineFade).setOnClickListener {
            goToSubjectSelect(PURPOSE_OUTLINE)
        }
        findViewById<CardView>(R.id.tileOutlineScan).setOnClickListener {
            goToSubjectSelect(PURPOSE_SCAN)
        }
        findViewById<CardView>(R.id.tileExtraStudy).setOnClickListener {
            startActivity(Intent(this, ExtraStudyActivity::class.java))
        }
        findViewById<CardView>(R.id.tileStudy).setOnClickListener {
            goToSubjectSelect(PURPOSE_STUDY)
        }
        findViewById<CardView>(R.id.tileExam).setOnClickListener {
            startActivity(Intent(this, ExamPickActivity::class.java))
        }
        findViewById<CardView>(R.id.tileWrongNotes).setOnClickListener {
            startActivity(Intent(this, WrongNotesActivity::class.java))
        }
        findViewById<CardView>(R.id.tileProgress).setOnClickListener {
            startActivity(Intent(this, ProgressActivity::class.java))
        }
        findViewById<CardView>(R.id.tileTodayTts).setOnClickListener {
            startActivity(Intent(this, TodayTtsActivity::class.java))
        }
        findViewById<CardView>(R.id.tileManage).setOnClickListener {
            startActivity(Intent(this, ContentManageHubActivity::class.java))
        }
        findViewById<CardView>(R.id.tileSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<CardView>(R.id.tileStudyLoad).setOnClickListener {
            startActivity(Intent(this, StudyLoadActivity::class.java))
        }
        findViewById<View>(R.id.rowHomeQuestSummary).setOnClickListener {
            startActivity(Intent(this, QuestActivity::class.java))
        }
        findViewById<TextView>(R.id.tabHomeToday).setOnClickListener { showHomeTab("today", animate = true) }
        findViewById<TextView>(R.id.tabHomeReview).setOnClickListener { showHomeTab("review", animate = true) }
        findViewById<TextView>(R.id.tabHomeSettings).setOnClickListener { showHomeTab("tools", animate = true) }
        wireTileReorder()
        val host = findViewById<View>(R.id.homePages)
        host.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            if (w > 0 && w != pagerWidth) layoutHomePager(w)
        }
        showHomeTab(AppPrefs.getHomeTab(this), animate = false)
        applyDdayQuestRow()
        host.post { layoutHomePager(host.width) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyHomeTileHeights()
        applyDdayQuestRow()
        bindHomeStats()
        pagerWidth = 0
        val host = findViewById<View>(R.id.homePages)
        host.post { layoutHomePager(host.width) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) bumpKeepScreen()
        if (tileDragging) {
            return super.dispatchTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeLocked = false
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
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
                    }
                }
            }
        }
        val swiped = gestureDetector.onTouchEvent(ev)
        if (swipeLocked || swiped) {
            if (ev.actionMasked == MotionEvent.ACTION_UP && !swiped) {
                switchHomeTabByDrag(ev.x - downX, ev.y - downY)
            }
            if (ev.actionMasked == MotionEvent.ACTION_UP ||
                ev.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                swipeLocked = false
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onStart() {
        super.onStart()
        examConflictLater = false
        FriendCircle.addListener(onFriends)
        scheduleTipRefresh()
        window.decorView.post {
            if (isDestroyed) return@post
            refreshHomeHeader()
        }
    }

    override fun onResume() {
        super.onResume()
        bindExamTileBadge()
        FirebaseSyncManager.addUiListener(onCloudProgress)
        tipHandler.postDelayed({
            if (isDestroyed) return@postDelayed
            DailyQuestStore.addDueCurveQuests(this)
            refreshHomeHeader()
        }, 120)
        if (FirebaseSyncManager.isSignedIn()) {
            FirebaseSyncManager.syncProgressNow(this) { _, _ ->
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    DailyQuestStore.addDueCurveQuests(this)
                    refreshHomeHeader()
                }
            }
        }
    }

    override fun onPause() {
        tipHandler.removeCallbacks(refreshCloudRun)
        FirebaseSyncManager.removeUiListener(onCloudProgress)
        super.onPause()
    }

    override fun onStop() {
        FriendCircle.removeListener(onFriends)
        tipHandler.removeCallbacks(tipTick)
        tipHandler.removeCallbacks(refreshCloudRun)
        super.onStop()
    }

    private fun scheduleTipRefresh() {
        tipHandler.removeCallbacks(tipTick)
        tipHandler.postDelayed(tipTick, StudyTips.millisUntilNext())
    }

    /** 지금 페이즈를 보여 주고, 넘어갈 때가 되면 제안한다. 바꾸는 것은 설정에서만 한다. */
    private fun bindPhaseLine() {
        val tv = findViewById<TextView>(R.id.tvPhaseLine)
        val cur = PhaseStore.current(this)
        val suggestion = PhaseStore.suggestion(this)
        if (suggestion == null) {
            val examToday = if (cur == 4) {
                val periods = PhaseStore.examPeriodsToday(this)
                val planned = StudyLoadStore.examPeriodsFor(this, StudyLoadStore.dowAt())
                when {
                    planned <= 0 -> "\n오늘은 모의고사 없이 퀘스트만 합니다"
                    periods.isEmpty() -> "\n오늘 모의고사를 마쳤습니다"
                    else -> "\n오늘 모의고사: ${periods.joinToString("·") { "${it}교시" }}"
                }
            } else ""
            tv.text = PhaseStore.title(cur) + examToday
            tv.setTypeface(null, android.graphics.Typeface.NORMAL)
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_header_muted))
        } else {
            tv.text = "${PhaseStore.title(cur)}\n${suggestion.reason}. ${suggestion.target}페이즈로 넘어갈 때입니다. 설정에서 바꿀 수 있습니다."
            tv.setTypeface(null, android.graphics.Typeface.BOLD)
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_header))
        }
        tv.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
    }

    private var examConflictDialog: android.app.AlertDialog? = null
    private var examConflictLater = false

    /** 폰과 태블릿의 시험일이 서로 다르면 어느 쪽을 따를지 묻는다. */
    private fun checkExamDateConflict() {
        if (isDestroyed || isFinishing || examConflictLater) return
        if (examConflictDialog?.isShowing == true) return
        ExamDateStore.reconcile(this)
        val list = ExamDateStore.conflicts(this)
        if (list.isEmpty()) return
        val msg = list.joinToString("\n\n") { c ->
            "${c.round}차 시험일\n" +
                "이 기기:  ${DateFormatters.dateOnly(c.mine)}  (${DdayCalculator.ddayToken(c.mine)})\n" +
                "다른 기기:  ${DateFormatters.dateOnly(c.other)}  (${DdayCalculator.ddayToken(c.other)})"
        }
        examConflictDialog = android.app.AlertDialog.Builder(this)
            .setTitle("시험일이 기기마다 다릅니다")
            .setMessage("$msg\n\n어느 쪽을 따를까요?")
            .setCancelable(false)
            .setPositiveButton("다른 기기 날짜") { _, _ ->
                ExamDateStore.followOther(this)
                refreshHomeHeader()
            }
            .setNegativeButton("이 기기 날짜") { _, _ ->
                ExamDateStore.keepMine(this)
                refreshHomeHeader()
            }
            .setNeutralButton("나중에") { _, _ -> examConflictLater = true }
            .show()
    }

    private fun refreshHomeHeader() {
        checkExamDateConflict()
        val pulse = SkillPulseStore.homeLine(this)
        findViewById<TextView>(R.id.tvHomeTip).text = pulse.ifBlank { StudyTips.current() }
        val dday = DdayCalculator.homeDisplay(this)
        val d2 = AppPrefs.getExam2DateMillis(this)
        val upcoming = DdayCalculator.isUpcoming(d2)
        if (!upcoming) showExamDate = false
        findViewById<TextView>(R.id.tvDdayMain).text =
            if (showExamDate && upcoming) DateFormatters.examPeekLine(d2) else dday.main
        val tvSecond = findViewById<TextView>(R.id.tvDdaySecond)
        if (dday.second.isNullOrBlank()) {
            tvSecond.visibility = View.GONE
        } else {
            tvSecond.visibility = View.VISIBLE
            tvSecond.text = dday.second
        }
        val tvSub = findViewById<TextView>(R.id.tvDdaySub)
        if (upcoming) {
            tvSub.visibility = View.GONE
        } else {
            tvSub.visibility = View.VISIBLE
            tvSub.text = dday.sub
        }
        bindPhaseLine()
        bindHomeStats()
        val recallDone = DailyQuestStore.recallDoneToday(this)
        val recallSnap = RecallSessionStore.load(this)
        val recallOpen = RecallSessionStore.openToday(this)
        val remaining = if (recallOpen && recallSnap != null) {
            (recallSnap.queueIds.size - recallSnap.index).coerceAtLeast(0)
        } else {
            0
        }
        val recallBusy = !recallDone && recallOpen
        val recoPeriod = PhaseStore.recommendedPeriod(this)
        findViewById<TextView>(R.id.tvTileRecallLabel).text = when {
            recoPeriod == null -> "인출학습"
            PhaseStore.periodDoneToday(this, recoPeriod) -> "인출학습\n${recoPeriod}교시 완료"
            else -> "인출학습\n${recoPeriod}교시 추천"
        }
        bindStatusBadge(R.id.tvTileRecallBadge, done = recallDone, inProgress = recallBusy, n = remaining)
        findViewById<TextView>(R.id.tvTileExtraLabel).text = "보충학습"
        findViewById<TextView>(R.id.tvTileScanLabel).text = "빠른 훑기"
        findViewById<TextView>(R.id.tvTileWrongLabel).text = "오답노트"
        findViewById<TextView>(R.id.tvTileProgressLabel).text = "학습기록"
        bindHomeQuests()
    }

    private fun showHomeTab(tab: String, animate: Boolean) {
        val key = when (tab) {
            "review" -> "review"
            "tools" -> "tools"
            else -> "today"
        }
        val next = tabKeys.indexOf(key).coerceAtLeast(0)
        if (next == tabIndex && pagerWidth > 0) {
            bindTabPills(key)
            return
        }
        tabIndex = next
        AppPrefs.setHomeTab(this, key)
        bindTabPills(key)
        slideHomePager(animate)
    }

    private fun tabPages(): List<View> = listOf(
        findViewById(R.id.layoutPageToday),
        findViewById(R.id.layoutTilesReview),
        findViewById(R.id.layoutTilesTools)
    )

    private fun layoutHomePager(width: Int) {
        if (width <= 0) return
        pagerWidth = width
        val pages = tabPages()
        pages.forEach { page ->
            page.visibility = View.VISIBLE
            page.alpha = 1f
            page.translationX = 0f
            page.minimumWidth = width
            val lp = page.layoutParams
            if (lp.width != width) {
                lp.width = width
                page.layoutParams = lp
            }
        }
        val strip = findViewById<View>(R.id.homePagesStrip)
        val stripW = width * pages.size
        strip.minimumWidth = stripW
        val slp = strip.layoutParams
        if (slp.width != stripW) {
            slp.width = stripW
            strip.layoutParams = slp
        }
        val host = findViewById<View>(R.id.homePages)
        val maxH = pages.maxOf { measurePageHeight(it, width) }
        if (host.layoutParams.height != maxH) {
            host.layoutParams.height = maxH
            host.requestLayout()
        }
        slideHomePager(animate = false)
    }

    private fun measurePageHeight(page: View, width: Int): Int {
        val wSpec = View.MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        page.measure(wSpec, hSpec)
        return page.measuredHeight.coerceAtLeast(1)
    }

    private fun slideHomePager(animate: Boolean) {
        val strip = findViewById<View>(R.id.homePagesStrip)
        val w = pagerWidth.let {
            if (it > 0) it else findViewById<View>(R.id.homePages).width
        }
        if (w <= 0) return
        val target = -tabIndex * w.toFloat()
        strip.animate().cancel()
        if (!animate) {
            strip.translationX = target
            return
        }
        strip.animate()
            .translationX(target)
            .setDuration(240)
            .setInterpolator(tabEase)
            .withLayer()
            .start()
    }

    private val tileTabGrids = listOf(
        "today" to R.id.layoutTilesToday,
        "review" to R.id.layoutTilesReview,
        "tools" to R.id.layoutTilesTools
    )

    private fun defaultTileNames(tab: String): List<String> = when (tab) {
        "today" -> listOf(
            "tileTodayTts", "tileStudy", "tileRecall",
            "tileQuests", "tileOutlineFade", "tileOutlineScan",
            "tileExtraStudy", "tileExam"
        )
        "review" -> listOf("tileWrongNotes", "tileProgress")
        else -> listOf("tileManage", "tileSettings", "tileStudyLoad")
    }

    private fun applyAllTileOrders() {
        tileTabGrids.forEach { (tab, id) -> applySavedTileOrder(findViewById(id), tab) }
    }

    /** 모의고사 타일: 4페이즈에서 오늘 볼 교시가 남았으면 추천 뱃지. */
    private fun bindExamTileBadge() {
        val tv = findViewById<TextView>(R.id.tvTileExamReco)
        val show = PhaseStore.current(this) == 4 && PhaseStore.examPeriodsToday(this).isNotEmpty()
        tv.visibility = if (show) View.VISIBLE else View.GONE
    }


    private fun tileGridLp(): GridLayout.LayoutParams {
        val d = resources.displayMetrics.density
        return GridLayout.LayoutParams().apply {
            width = 0
            height = resources.getDimensionPixelSize(R.dimen.home_screen_tile_min)
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            rowSpec = GridLayout.spec(GridLayout.UNDEFINED)
            setGravity(Gravity.FILL)
            setMargins(
                (5 * d).roundToInt(),
                (8 * d).roundToInt(),
                (5 * d).roundToInt(),
                (8 * d).roundToInt()
            )
        }
    }

    private fun applySavedTileOrder(grid: GridLayout, tab: String) {
        val defaults = defaultTileNames(tab)
        val saved = AppPrefs.getHomeTileOrder(this, tab)
        // 모의고사가 학습 탭으로 처음 올라오면 본문학습 바로 뒤에 둔다.
        val examFirstTime = tab == "today" && "tileExam" in defaults && "tileExam" !in saved
        val base = saved.filter { it in defaults } +
            defaults.filter { it !in saved && !(examFirstTime && it == "tileExam") }
        val names = if (examFirstTime) {
            val at = (base.indexOf("tileStudy") + 1).coerceIn(0, base.size)
            base.toMutableList().apply { add(at, "tileExam") }
        } else base
        val kids = (0 until grid.childCount).map { grid.getChildAt(it) }
        val byName = kids.associateBy { resources.getResourceEntryName(it.id) }
        val ordered = names.mapNotNull { byName[it] }
        if (ordered.size != kids.size || ordered.zip(kids).any { it.first !== it.second }) {
            placeTiles(grid, ordered)
        }
    }

    private fun placeTiles(grid: GridLayout, tiles: List<View>) {
        grid.removeAllViews()
        tiles.forEach { tile -> grid.addView(tile, tileGridLp()) }
    }

    private fun saveTileOrder(grid: GridLayout, tab: String) {
        val names = (0 until grid.childCount).map {
            resources.getResourceEntryName(grid.getChildAt(it).id)
        }
        AppPrefs.setHomeTileOrder(this, tab, names)
    }

    private fun swapTiles(grid: GridLayout, a: View, b: View) {
        val kids = (0 until grid.childCount).map { grid.getChildAt(it) }.toMutableList()
        val ia = kids.indexOf(a)
        val ib = kids.indexOf(b)
        if (ia < 0 || ib < 0 || ia == ib) return
        kids[ia] = b
        kids[ib] = a
        placeTiles(grid, kids)
    }

    private fun tabOfGrid(grid: View): String =
        tileTabGrids.firstOrNull { it.second == grid.id }?.first ?: "today"

    private fun wireTileReorder() {
        applyAllTileOrders()
        bindExamTileBadge()
        tileTabGrids.forEach { (_, id) ->
            val grid0 = findViewById<GridLayout>(id)
            for (i in 0 until grid0.childCount) {
                val tile = grid0.getChildAt(i)
                tile.setOnLongClickListener { v ->
                    val name = resources.getResourceEntryName(v.id)
                    val data = ClipData.newPlainText("home_tile", name)
                    tileDragging = v.startDragAndDrop(data, View.DragShadowBuilder(v), v, 0)
                    true
                }
                tile.setOnDragListener { v, e ->
                    when (e.action) {
                        DragEvent.ACTION_DRAG_STARTED ->
                            e.clipDescription.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
                        DragEvent.ACTION_DRAG_ENTERED -> {
                            if (v !== e.localState) {
                                v.animate().scaleX(0.96f).scaleY(0.96f).duration = 80
                            }
                            true
                        }
                        DragEvent.ACTION_DRAG_EXITED -> {
                            v.animate().scaleX(1f).scaleY(1f).duration = 80
                            true
                        }
                        DragEvent.ACTION_DROP -> {
                            val src = e.localState as? View ?: return@setOnDragListener false
                            val grid = v.parent as? GridLayout ?: return@setOnDragListener true
                            if (src.parent !== grid || src === v) {
                                return@setOnDragListener true
                            }
                            swapTiles(grid, src, v)
                            saveTileOrder(grid, tabOfGrid(grid))
                            applyHomeTileHeights()
                            val host = findViewById<View>(R.id.homePages)
                            if (host.width > 0) layoutHomePager(host.width)
                            true
                        }
                        DragEvent.ACTION_DRAG_ENDED -> {
                            v.animate().scaleX(1f).scaleY(1f).duration = 80
                            tileDragging = false
                            true
                        }
                        else -> true
                    }
                }
            }
        }
    }

    private fun applyHomeTileHeights() {
        val h = resources.getDimensionPixelSize(R.dimen.home_screen_tile_min)
        val ids = intArrayOf(
            R.id.tileTodayTts, R.id.tileStudy, R.id.tileRecall, R.id.tileQuests,
            R.id.tileOutlineFade, R.id.tileOutlineScan, R.id.tileExtraStudy, R.id.tileWrongNotes, R.id.tileExam,
            R.id.tileProgress, R.id.tileManage, R.id.tileSettings, R.id.tileStudyLoad
        )
        ids.forEach { id ->
            val v = findViewById<View>(id)
            val lp = v.layoutParams
            if (lp.height != h) {
                lp.height = h
                v.layoutParams = lp
            }
        }
        val inner = findViewById<View>(R.id.layoutDdayInner)
        val padV = resources.getDimensionPixelSize(R.dimen.home_dday_padding_v)
        if (inner.paddingTop != padV || inner.paddingBottom != padV) {
            inner.setPadding(inner.paddingLeft, padV, inner.paddingRight, padV)
        }
        val dday = findViewById<View>(R.id.cardDday)
        val mlp = dday.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val top = resources.getDimensionPixelSize(R.dimen.home_dday_margin_top)
        if (mlp.topMargin != top) {
            mlp.topMargin = top
            dday.layoutParams = mlp
        }
    }

    private fun applyDdayQuestRow() {
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val row = findViewById<LinearLayout>(R.id.rowDdayQuest)
        row.clipChildren = false
        row.clipToPadding = false
        findViewById<ViewGroup>(R.id.layoutDdayInner).apply {
            clipChildren = false
            clipToPadding = false
        }
        row.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        row.gravity = if (land) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
        val gap = (12 * resources.displayMetrics.density).toInt()
        val dday = findViewById<View>(R.id.tvDdayMain)
        val dlp = dday.layoutParams as LinearLayout.LayoutParams
        dlp.width = if (land) 0 else ViewGroup.LayoutParams.MATCH_PARENT
        dlp.weight = if (land) 1f else 0f
        dlp.marginEnd = if (land) gap else 0
        dday.layoutParams = dlp
        val quest = findViewById<View>(R.id.rowHomeQuestSummary)
        val qlp = quest.layoutParams as LinearLayout.LayoutParams
        qlp.width = if (land) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        qlp.weight = 0f
        qlp.topMargin = if (land) 0 else (6 * resources.displayMetrics.density).toInt()
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        qlp.marginEnd = when {
            land && tablet -> (148 * resources.displayMetrics.density).toInt()
            land -> (16 * resources.displayMetrics.density).toInt()
            else -> 0
        }
        quest.translationY = if (land && tablet) -8 * resources.displayMetrics.density else 0f
        quest.minimumWidth = 0
        quest.layoutParams = qlp
        val summary = findViewById<TextView>(R.id.tvHomeQuestSummary)
        val slp = summary.layoutParams as LinearLayout.LayoutParams
        slp.width = if (land) ViewGroup.LayoutParams.WRAP_CONTENT else 0
        slp.weight = if (land) 0f else 1f
        summary.layoutParams = slp
        val ddayTv = findViewById<TextView>(R.id.tvDdayMain)
        ddayTv.maxLines = 1
        ddayTv.ellipsize = android.text.TextUtils.TruncateAt.END
        summary.maxLines = if (land) 1 else 2
        val screen = resources.displayMetrics.widthPixels
        summary.maxWidth = if (land) (screen * 0.42f).toInt() else Integer.MAX_VALUE
        summary.ellipsize = android.text.TextUtils.TruncateAt.END
        summary.gravity = Gravity.CENTER
        val padH = ((when {
            land && tablet -> 38
            land -> 22
            else -> 10
        }) * resources.displayMetrics.density).toInt()
        quest.setPadding(padH, quest.paddingTop, padH, quest.paddingBottom)
    }

    private fun bindTabPills(key: String) {
        styleHomeTab(findViewById(R.id.tabHomeToday), key == "today")
        styleHomeTab(findViewById(R.id.tabHomeReview), key == "review")
        styleHomeTab(findViewById(R.id.tabHomeSettings), key == "tools")
    }

    private fun styleHomeTab(tab: TextView, on: Boolean) {
        tab.setBackgroundResource(if (on) R.drawable.bg_home_tab_on else R.drawable.bg_home_tab_off)
        tab.setTextColor(
            ContextCompat.getColor(this, if (on) R.color.text_on_header else R.color.text_sub)
        )
        tab.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun bindHomeQuests() {
        val open = DailyQuestStore.openQuests(this)
        val backlog = DailyQuestStore.backlog(this).size
        val n = open.size + backlog
        val questSummary = findViewById<TextView>(R.id.tvHomeQuestSummary)
        val waitRecall = RecallSessionStore.openToday(this) ||
            (!DailyQuestStore.recallDoneToday(this) &&
                DailyQuestStore.todayQuests(this).isEmpty() &&
                DailyQuestStore.gradedToday(this) <= 0)
        val questN = if (waitRecall) 0 else n
        questSummary.text = when {
            waitRecall -> {
                val reco = PhaseStore.recommendedPeriod(this)
                val phase = PhaseStore.current(this)
                val examDay = phase == 4 && StudyLoadStore.examPeriodsFor(this, StudyLoadStore.dowAt()) > 0
                if (examDay) "오늘의 퀘스트 · 모의고사를 풀면 생깁니다."
                else if (phase >= 3) "오늘의 퀘스트 · 사례 인출을 하면 생깁니다."
                else if (reco == null) "오늘의 퀘스트 · 먼저 인출학습을 하세요."
                else "오늘의 퀘스트 · 먼저 ${reco}교시 인출학습을 하세요."
            }
            questN == 0 -> "오늘의 퀘스트 완료"
            else -> "오늘의 퀘스트 ${questN}개"
        }
        questSummary.textSize = if (waitRecall) 15f else 20f
        val questDone = DailyQuestStore.questsCompleteToday(this)
        val questRow = findViewById<View>(R.id.rowHomeQuestSummary)
        if (questDone) {
            questRow.setBackgroundResource(R.drawable.bg_home_quest_chip_done)
            questSummary.setTextColor(ContextCompat.getColor(this, R.color.recommend_badge_text))
        } else {
            questRow.setBackgroundResource(R.drawable.bg_home_quest_chip)
            questSummary.setTextColor(ContextCompat.getColor(this, R.color.quest_chip_text))
        }
        val questBusy = !questDone && !waitRecall &&
            DailyQuestStore.todayQuests(this).any { it.done || it.progress > 0 }
        findViewById<TextView>(R.id.tvTileQuestLabel).text = "퀘스트"
        bindStatusBadge(
            R.id.tvTileQuestBadge,
            done = questDone,
            inProgress = questBusy,
            n = questN
        )
        applyDdayQuestRow()
    }

    private fun bindStatusBadge(id: Int, done: Boolean, inProgress: Boolean, n: Int) {
        bindStatusBadge(findViewById(id), done, inProgress, n)
    }

    private fun bindHomeStats() {
        val showAchieve = AppPrefs.showAchievePct(this)
        val showStable = AppPrefs.showStablePct(this)
        val pending = FriendCircle.incoming.size
        val head = findViewById<TextView>(R.id.tvHomeFriendHead)
        head.text = if (pending > 0) "요청 $pending" else "비교"
        head.setTextColor(ContextCompat.getColor(this, if (pending > 0) R.color.accent else R.color.text_on_header_muted))
        findViewById<View>(R.id.tvHomeStatAchieveHead).visibility =
            if (showAchieve) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tvHomeStatStableHead).visibility =
            if (showStable) View.VISIBLE else View.GONE
        val dual = PhaseStore.current(this) >= 4
        findViewById<TextView>(R.id.tvHomeStatAchieveHead).text = if (dual) "개념안정" else "달성"
        findViewById<TextView>(R.id.tvHomeStatStableHead).text = if (dual) "사례안정" else "안정"
        applyStatColumnWidths(showAchieve, showStable)
        val box = findViewById<LinearLayout>(R.id.layoutFriendStatRows)
        box.removeAllViews()
        val snap = StudyProgressStore.mastery(this)
        val streakRun = StudyWeekStore.studyStreakRun(this)
        val streak = streakRun.first
        TrophyStore.evaluate(this, snap.fillPct, snap.stable, streakRun)
        // 페이즈에 따라 달성·안정·신규의 기준이 바뀐다. 1·2페이즈는 인출학습, 3·4페이즈는 사례.
        val stats = PhaseStore.homeStats(this)
        box.addView(statRow("나", streak, stats.achievePct, stats.stablePct, stats.fresh, TrophyStore.count(this), showAchieve, showStable, stats.weekAchieve, stats.weekStable))
        FriendCircle.friends.forEach { friend ->
            val a = if (stats.dual) friend.stable else friend.achieve
            val s = if (stats.isCase) friend.caseStable else friend.stable
            val f = if (stats.isCase) friend.caseFresh else friend.fresh
            box.addView(statRow(FriendCircle.displayName(this, friend), friend.streak, a, s, f, friend.trophies, showAchieve, showStable, null, null))
        }
        FriendCircle.publish(this)
    }

    private fun alertFriendRequests() {
        val pending = FriendCircle.incoming
        if (pending.isEmpty()) return
        val ids = pending.map { it.fromUid }.toSet()
        if (ids == alertedFriendIds) return
        alertedFriendIds = ids
        val names = pending.joinToString(", ") { it.name }
        val message = if (pending.size == 1) {
            "${names}님이 친구 요청을 보냈습니다."
        } else {
            "친구 요청이 ${pending.size}개 있습니다. $names"
        }
        confirmChoice(message, "확인하러 가기") {
            startActivity(Intent(this, FriendActivity::class.java))
        }
    }

    private fun statRow(
        name: String,
        streak: Int,
        achieve: Int,
        stable: Int,
        fresh: Int,
        trophies: Int,
        showAchieve: Boolean,
        showStable: Boolean,
        achieveDelta: Int?,
        stableDelta: Int?
    ): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(4), 0, 0)
        val phone = phonePortraitStats()
        row.addView(statName(name, if (phone) 44 else 64))
        row.addView(statCell(statText("${streak}일", streak > 0, null, ""), if (phone) 1.02f else 1f))
        if (showAchieve) {
            val t = if (achieve < 0) "-" else "${achieve}%"
            row.addView(statCell(statText(t, false, achieveDelta, "%"), if (phone) 1.55f else 1f))
        }
        if (showStable) {
            val t = if (stable < 0) "-" else "${stable}%"
            row.addView(statCell(statText(t, false, stableDelta, ""), if (phone) 1.36f else 1f))
        }
        val freshText = if (fresh < 0) "-" else "${fresh}장"
        row.addView(statCell(statText(freshText, fresh > 0, null, ""), if (phone) 0.86f else 1f))
        val trophyText = if (trophies < 0) "-" else "${trophies}개"
        row.addView(statCell(statText(trophyText, false, null, ""), if (phone) 0.8f else 1f))
        return row
    }

    /** 폰 세로에서는 증가 수치가 있는 달성·안정 칸을 넓힌다. */
    private fun phonePortraitStats(): Boolean =
        !isLandscape() && resources.configuration.smallestScreenWidthDp < 600

    private fun applyStatColumnWidths(showAchieve: Boolean, showStable: Boolean) {
        val phone = phonePortraitStats()
        val headRow = findViewById<TextView>(R.id.tvHomeFriendHead).parent as LinearLayout
        val weights = ArrayList<Float>()
        weights.add(if (phone) 1.02f else 1f)
        if (showAchieve) weights.add(if (phone) 1.55f else 1f)
        if (showStable) weights.add(if (phone) 1.36f else 1f)
        weights.add(if (phone) 0.86f else 1f)
        weights.add(if (phone) 0.8f else 1f)
        var index = 0
        for (i in 0 until headRow.childCount) {
            val child = headRow.getChildAt(i) as TextView
            val lp = child.layoutParams as LinearLayout.LayoutParams
            child.maxLines = 1
            child.ellipsize = android.text.TextUtils.TruncateAt.END
            child.includeFontPadding = false
            if (child.id == R.id.tvHomeFriendHead) {
                lp.width = dp(if (phone) 44 else 64)
                lp.weight = 0f
                child.textSize = 12f
            } else if (child.visibility == View.VISIBLE) {
                lp.width = 0
                lp.weight = weights[index]
                index++
                child.textSize = 12f
            }
            child.layoutParams = lp
        }
    }

    private fun statName(name: String, widthDp: Int): TextView {
        val tv = TextView(this)
        tv.text = name
        tv.textSize = 12f
        tv.maxLines = 1
        tv.includeFontPadding = false
        tv.ellipsize = android.text.TextUtils.TruncateAt.END
        tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_header))
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        tv.layoutParams = LinearLayout.LayoutParams(dp(widthDp), LinearLayout.LayoutParams.WRAP_CONTENT)
        return tv
    }

    private fun statCell(text: CharSequence, weight: Float): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.gravity = Gravity.CENTER
        tv.textSize = 12f
        tv.maxLines = 1
        tv.includeFontPadding = false
        tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_header))
        tv.setTypeface(tv.typeface, Typeface.BOLD)
        tv.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
        return tv
    }

    private fun statText(base: String, up: Boolean, delta: Int?, suffix: String): CharSequence {
        val color = ContextCompat.getColor(
            this,
            if (up) R.color.stat_delta_up else R.color.text_on_header
        )
        if (delta == null || delta == 0) {
            val span = SpannableString(base)
            span.setSpan(ForegroundColorSpan(color), 0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return span
        }
        val extra = if (delta > 0) " ↑$delta$suffix" else " ↓${-delta}$suffix"
        val deltaColor = ContextCompat.getColor(
            this,
            if (delta > 0) R.color.stat_delta_up else R.color.stat_delta_down
        )
        val span = SpannableString(base + extra)
        span.setSpan(ForegroundColorSpan(color), 0, base.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span.setSpan(ForegroundColorSpan(deltaColor), base.length, span.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return span
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun goToSubjectSelect(purpose: String) {
        val intent = Intent(this, SubjectSelectActivity::class.java)
        intent.putExtra(EXTRA_PURPOSE, purpose)
        startActivity(intent)
    }

    private fun switchHomeTabByDrag(dx: Float, dy: Float): Boolean {
        val min = 72f * resources.displayMetrics.density
        if (abs(dx) < min || abs(dx) < abs(dy) * 1.15f) return false
        val next = if (dx < 0) tabIndex + 1 else tabIndex - 1
        if (next !in tabKeys.indices) return false
        showHomeTab(tabKeys[next], animate = true)
        return true
    }

    private inner class HomeSwipeListener : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            if (e1 == null) return false
            if (abs(velocityX) < 380) return false
            return switchHomeTabByDrag(e2.x - e1.x, e2.y - e1.y)
        }
    }
}