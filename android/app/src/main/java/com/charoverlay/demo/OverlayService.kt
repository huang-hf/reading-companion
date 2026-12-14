package com.charoverlay.demo

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class OverlayService : AccessibilityService() {

    companion object {
        @Volatile
        var alive = false

        @Volatile
        var instance: OverlayService? = null

        private const val PREFS = "char_overlay"
        private const val MATCH = -1 // ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = -2  // ViewGroup.LayoutParams.WRAP_CONTENT

        private val PAPER = 0xFFF6F1E7.toInt()
        private val INK = 0xFF1F1C18.toInt()
        private val MUTED = 0xFF6B6257.toInt()
        private val CARD = 0xFFFDFBF6.toInt()
        private val LINE = 0xFFE4DCCD.toInt()
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())

    private var ballView: View? = null
    private var overlay: View? = null

    private var book: Book? = null
    private var chapter = 1
    private var scanning = false

    // ---------------------------------------------------------------- 生命周期

    override fun onServiceConnected() {
        super.onServiceConnected()
        alive = true
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        book = runCatching { BookStore.load(this) }.getOrNull()
        chapter = loadChapter()
        Diag.log(this, "服务已连接（无障碍开启/重启）")
        // 每次启动都写一次，供主界面兜底状态判断
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("service_connected", true)
            .putLong("service_connected_at", System.currentTimeMillis())
            .apply()
        if (book == null) toast("内置数据读取失败") else showBall()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        Diag.log(this, "onInterrupt（被系统打断）")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Diag.log(this, "服务被解绑（无障碍关闭/被系统回收）")
        alive = false
        instance = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("service_connected", false)
            .apply()
        clearOverlay()
        hideBallQuiet()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        alive = false
        instance = null
        clearOverlay()
        hideBallQuiet()
        super.onDestroy()
    }

    /** 从 App 内或被长按菜单调用：彻底退出，不用进系统设置 */
    fun shutDown() {
        Diag.log(this, "用户主动退出悬浮球（disableSelf）")
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("service_connected", false)
            .apply()
        clearOverlay()
        hideBallQuiet()
        toast("已退出悬浮球")
        main.postDelayed({
            runCatching { disableSelf() }
        }, 300)
    }

    // ---------------------------------------------------------------- 悬浮球

    private fun showBall() {
        if (ballView != null) return
        if (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("ball_hidden", false)) return
        val size = dp(54)
        val v = TextView(this).apply {
            text = "人"
            setTextColor(PAPER)
            textSize = 20f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_ball)
            elevation = dp(8).toFloat()
        }
        val sp = getSharedPreferences(PREFS, MODE_PRIVATE)
        // 位置记忆：上次拖到哪就放回哪；没有记录（或屏幕变小放不下）就回到默认位置
        val maxX = (screenW() - size - dp(4)).coerceAtLeast(0)
        val maxY = (screenH() - size - dp(4)).coerceAtLeast(0)
        val defX = (screenW() - size - dp(10)).coerceIn(0, maxX)
        val defY = (screenH() * 2 / 3).coerceIn(0, maxY)
        val savedX = sp.getInt("ball_x", Int.MIN_VALUE)
        val savedY = sp.getInt("ball_y", Int.MIN_VALUE)
        val p = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX == Int.MIN_VALUE) defX else savedX.coerceIn(0, maxX)
            y = if (savedY == Int.MIN_VALUE) defY else savedY.coerceIn(0, maxY)
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false
        var longFired = false
        val longPress = Runnable {
            longFired = true
            showBallMenu()
        }
        val savePos = Runnable {
            sp.edit().putInt("ball_x", p.x).putInt("ball_y", p.y).apply()
        }

        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    downRawX = e.rawX
                    downRawY = e.rawY
                    moved = false
                    longFired = false
                    main.postDelayed(longPress, 550)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downRawX).toInt()
                    val dy = (e.rawY - downRawY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        main.removeCallbacks(longPress)
                    }
                    // 拖的时候也别让它飘出屏幕（否则松手后就找不回来了）
                    p.x = (startX + dx).coerceIn(0, maxX)
                    p.y = (startY + dy).coerceIn(0, maxY)
                    runCatching { wm.updateViewLayout(v, p) }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    if (moved) main.post(savePos)
                    if (!moved && !longFired) capture()
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (moved) main.post(savePos)
                }
            }
            true
        }

        runCatching { wm.addView(v, p) }.onSuccess {
            ballView = v
        }.onFailure {
            toast("悬浮球加不上：${it.message}")
        }
    }

    private fun hideBallQuiet() {
        ballView?.let { runCatching { wm.removeView(it) } }
        ballView = null
    }

    /** 从 App 里把收起的悬浮球放回来 */
    fun reShowBall() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("ball_hidden", false).apply()
        Diag.log(this, "从 App 重新显示悬浮球")
        showBall()
    }

    // ---------------------------------------------------------------- 截屏 + OCR

    private fun capture() {
        if (scanning) return
        scanning = true
        toast("正在看这一页…")

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val hb = screenshot.hardwareBuffer
                    val bmp: Bitmap? = try {
                        Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (t: Throwable) {
                        null
                    } finally {
                        runCatching { hb.close() }
                    }
                    if (bmp == null) {
                        scanning = false
                        showMessage(
                            "截图拿不到像素",
                            "系统给回了空图像。微信读书的正文页可能开了防截屏。"
                        )
                        return
                    }
                    Ocr.run(bmp) { r ->
                        scanning = false
                        handleOcr(r, bmp.width, bmp.height)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    scanning = false
                    showMessage(
                        "截不到这一屏",
                        "系统返回错误码 $errorCode。多半是这一屏开了防截屏（FLAG_SECURE）。"
                    )
                }
            }
        )
    }

    private fun handleOcr(r: OcrResult?, bw: Int, bh: Int) {
        // 每次识别都取一次，导入新版数据包后不用重启服务
        val b = runCatching { BookStore.load(this) }.getOrNull() ?: run {
            showMessage("书籍数据读取失败", "请换一本书，或在读书伴侣里重新导入这本书的人物数据。", "切换书籍") { showBookPicker() }
            return
        }
        val changedBook = book?.id != b.id
        book = b
        if (changedBook) chapter = loadChapter()
        if (b.chapters.none { it.index == chapter }) chapter = b.chapters.firstOrNull()?.index ?: 1
        if (r == null) {
            showMessage("识别失败", "这一屏没能跑通文字识别。")
            return
        }
        if (r.text.isBlank()) {
            showMessage("这一页没认出字", "可能是图片页、空白页，或者这屏是版权保护页。")
            return
        }

        val pageChapter = detectChapter(r.text)?.takeIf { n -> b.chapters.any { it.index == n } } ?: chapter
        val dict = b.characters.filter { it.revealAt <= pageChapter }.map { it.id to it.names }
        val hits = Matcher.find(r.text, dict)
        if (hits.isEmpty()) {
            // 没有匹配到当前书时，不把别的书的页码写入本书进度。
            val outsideRange = b.characters.any { c ->
                c.revealAt > pageChapter && c.names.any { it.isNotBlank() && it in r.text }
            }
            val suggestion = if (outsideRange) null else Matcher.suggestBook(r.text,
                BookStore.list(this).asSequence().filter { it.id != b.id }
                    .mapNotNull { runCatching { BookStore.load(this, it.id) }.getOrNull() })
            showNoCharacterMatch(b, pageChapter, outsideRange, suggestion)
            return
        }
        if (pageChapter != chapter) {
            chapter = pageChapter
            saveChapter()
        }
        showResult(b, r, hits, bw, bh)
    }

    private fun showNoCharacterMatch(b: Book, pageChapter: Int, outsideRange: Boolean, suggestion: Book?) {
        val host = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { closeStage() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = roundBg(CARD, 18f)
            setPadding(dp(22), dp(20), dp(22), dp(18))
        }
        card.addView(TextView(this).apply {
            text = when {
                suggestion != null -> "可能选错了书"
                outsideRange -> "请核对阅读章节"
                else -> "这页暂时没匹配到人物"
            }
            setTextColor(INK)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "本次使用《${b.title}》 · ${b.chapterTitle(pageChapter)}\n\n" + when {
                suggestion != null -> "这页的人名与《${suggestion.title}》相符。切换后，再点一次悬浮球查人。"
                outsideRange -> "本书收录了这页的人名，但当前章节还没有显示。请核对书名和章节。"
                else -> "请先核对书名和章节。这页可能没写出人名。如果有，人物库可能漏收了这个人，或译名、别名与正文不同。"
            }
            setTextColor(MUTED)
            textSize = 13f
            setLineSpacing(dp(4).toFloat(), 1f)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        fun action(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            setTextColor(INK)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(11), dp(8), dp(11))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            isClickable = true
            setOnClickListener { onClick() }
        }
        if (suggestion != null) {
            card.addView(action("切换到《${suggestion.title}》") {
                switchBook(suggestion.id)
                closeStage()
            }.apply {
                setTextColor(PAPER)
                background = roundBg(0xFF235F50.toInt(), 12f)
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) })
        }
        card.addView(action(if (suggestion == null) "切换书籍" else "选择其他书籍") { showBookPicker() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14) })
        card.addView(action("改章节") { showChapterPickerDirect() },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        card.addView(action("知道了") { closeStage() }.apply {
            setTextColor(PAPER)
            background = roundBg(INK, 12f)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val scroll = ScrollView(this).apply { addView(card, FrameLayout.LayoutParams(MATCH, WRAP)) }
        host.addView(scroll, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.CENTER
            setMargins(dp(24), insetTop() + dp(8), dp(24), insetBottom() + dp(8))
        })
        openStage(host)
    }

    private fun detectChapter(text: String): Int? {
        val m = Regex("第\\s*([0-9]{1,3}|[一二三四五六七八九十]{1,3})\\s*章").find(text)
        if (m != null) {
            val raw = m.groupValues[1]
            val n = raw.toIntOrNull() ?: cnToInt(raw)
            if (n != null && n in 1..99) return n
        }
        // 微信读书的章节标题常常只有一个数字（页面顶部一个大大的「八」），没有「第…章」三个字
        val lines = text.split('\n')
        val limit = minOf(lines.size, 6)
        for (i in 0 until limit) {
            val t = lines[i].trim()
            if (t.isEmpty() || t.length > 2) continue
            val n = t.toIntOrNull() ?: if (t.length == 1) cnToInt(t) else null
            if (n != null && n in 1..99) return n
        }
        return null
    }

    private fun cnToInt(s: String): Int? {
        val map = mapOf(
            '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
            '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        if (s.length == 1) {
            return map[s[0]] ?: if (s[0] == '十') 10 else null
        }
        if (s.length == 2) {
            if (s[0] == '十') return 10 + (map[s[1]] ?: return null)
            if (s[1] == '十') return (map[s[0]] ?: return null) * 10
            return null
        }
        if (s.length == 3) {
            val a = map[s[0]] ?: return null
            val b = map[s[2]] ?: return null
            if (s[1] == '十') return a * 10 + b
        }
        return null
    }

    // ---------------------------------------------------------------- 结果层

    private fun showResult(b: Book, r: OcrResult, hits: List<Matcher.Hit>, bw: Int, bh: Int) {
        val host = FrameLayout(this)

        val hv = HighlightView(this)
        val boxes = ArrayList<HighlightView.Box>()
        for (h in hits) {
            val c = b.char(h.id) ?: continue
            val rect = r.rectFor(h.start, h.end) ?: continue
            boxes.add(HighlightView.Box(rect, h.id, c.name))
        }
        hv.setData(boxes, bw, bh)
        hv.onEmptyTap = { closeStage() }
        hv.onPick = { id -> showCard(host, b, id) }
        host.addView(hv, FrameLayout.LayoutParams(MATCH, MATCH))

        val uniq = LinkedHashMap<String, Character>()
        for (h in hits) b.char(h.id)?.let { uniq.putIfAbsent(it.id, it) }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(CARD, 18f)
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "本页 ${uniq.size} 人 · ${b.chapterTitle(chapter)}"
            setTextColor(INK)
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
        }
        val change = TextView(this).apply {
            text = "改章节"
            setTextColor(MUTED)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = roundBg(0x00FFFFFF, 9f, LINE)
            setOnClickListener {
                showChapterPicker(host, b) { ch ->
                    chapter = ch
                    saveChapter()
                    closeStage()
                    toast("已切到${b.chapterTitle(ch)}，再点一次悬浮球")
                }
            }
        }
        head.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(change)
        head.addView(TextView(this).apply {
            text = "✕"
            setTextColor(MUTED)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(2), dp(2), dp(2))
            setOnClickListener { closeStage() }
        })
        bar.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        val hsv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in uniq.values) {
            row.addView(
                chip(c.name) { showCard(host, b, c.id) },
                LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(8) }
            )
        }
        hsv.addView(row)
        bar.addView(hsv, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val graphBtn = TextView(this).apply {
            text = "关系图 →"
            setTextColor(INK)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(2))
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { openGraph(host, b) }
        }
        val bookBtn = TextView(this).apply {
            text = "换书 · 《${b.title}》"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(INK)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(2))
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { showBookPicker() }
        }
        btnRow.addView(graphBtn, LinearLayout.LayoutParams(0, WRAP, 1f))
        btnRow.addView(bookBtn, LinearLayout.LayoutParams(0, WRAP, 2f))
        bar.addView(btnRow, LinearLayout.LayoutParams(MATCH, WRAP))

        val hint = TextView(this).apply {
            text = "橙色框＝本页人物 · 点框看卡片 · 点空白关闭"
            setTextColor(0xFFA09484.toInt())
            textSize = 10f
            gravity = Gravity.CENTER
        }
        bar.addView(hint, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })

        val lp = FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.BOTTOM
            setMargins(dp(10), 0, dp(10), dp(12) + insetBottom())
        }
        host.addView(bar, lp)

        // 右上角显式退出
        host.addView(TextView(this).apply {
            text = "✕ 退出"
            setTextColor(INK)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = roundBg(CARD, 14f, LINE)
            setOnClickListener { closeStage() }
        }, FrameLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, insetTop() + dp(8), dp(14), 0)
        })

        openStage(host)
    }

    // ---------------------------------------------------------------- 人物卡片

    private fun showCard(host: FrameLayout, b: Book, id: String, graphChapter: Int? = null) {
        val c = b.char(id) ?: return
        val atChapter = graphChapter ?: chapter

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { host.removeView(this) }
        }

        val card = ScrollView(this).apply {
            background = roundBg(CARD, 20f)
            isFillViewport = false
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(inner, FrameLayout.LayoutParams(MATCH, WRAP))
        scrim.elevation = dp(20).toFloat()
        scrim.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.BOTTOM
            setMargins(dp(10), 0, dp(10), dp(12) + insetBottom())
        })

        // 名字 + 身份
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(TextView(this).apply {
            text = c.name
            setTextColor(INK)
            textSize = 23f
            setTypeface(null, Typeface.BOLD)
        })
        if (c.role.isNotEmpty()) {
            nameRow.addView(TextView(this).apply {
                text = c.role
                setTextColor(MUTED)
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = roundBg(0x00FFFFFF, 9f, LINE)
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10) })
        }
        inner.addView(nameRow, LinearLayout.LayoutParams(MATCH, WRAP))

        if (c.tag.isNotEmpty()) {
            inner.addView(TextView(this).apply {
                text = c.tag
                setTextColor(0xFFA09484.toInt())
                textSize = 12f
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
        }

        inner.addView(divider(), LinearLayout.LayoutParams(MATCH, 1).apply { topMargin = dp(14) })

        inner.addView(TextView(this).apply {
            text = "到${b.chapterTitle(atChapter)}为止"
            setTextColor(MUTED)
            textSize = 11f
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })

        inner.addView(TextView(this).apply {
            text = b.summaryAt(id, atChapter)
            setTextColor(0xFF3B3730.toInt())
            textSize = 14f
            setLineSpacing(dp(4).toFloat(), 1f)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

        val rels = b.relationsOf(id, atChapter)
        if (rels.isNotEmpty()) {
            inner.addView(TextView(this).apply {
                text = "关系"
                setTextColor(MUTED)
                textSize = 11f
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

            for (r in rels) {
                val other = b.char(r.other(id)) ?: continue
                if (other.revealAt > atChapter) continue
                val p = r.at(atChapter) ?: continue
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(8))
                }
                val dot = View(this).apply {
                    background = roundBg(kindColor(p.kind), 4f)
                }
                row.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(8) })
                row.addView(TextView(this).apply {
                    text = p.label
                    setTextColor(INK)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                })
                row.addView(TextView(this).apply {
                    text = " · ${other.name}"
                    setTextColor(INK)
                    textSize = 13f
                })
                row.addView(TextView(this).apply {
                    text = p.type
                    setTextColor(MUTED)
                    textSize = 11f
                    setPadding(dp(8), 0, 0, 0)
                })
                row.setOnClickListener {
                    host.removeView(scrim)
                    showCard(host, b, other.id, graphChapter)
                }
                inner.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }

        // 底部按钮
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        if (graphChapter == null) btns.addView(TextView(this).apply {
            text = "关系图"
            setTextColor(INK)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(11), 0, dp(11))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            setOnClickListener {
                host.removeView(scrim)
                openGraph(host, b, id)
            }
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })

        btns.addView(TextView(this).apply {
            text = if (graphChapter == null) "关闭" else "返回关系图"
            setTextColor(PAPER)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(11), 0, dp(11))
            background = roundBg(INK, 12f)
            setOnClickListener { host.removeView(scrim) }
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })

        inner.addView(btns, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        host.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))

        // 卡片太高就限高，内容可滚动
        card.post {
            val maxH = screenH() - insetTop() - insetBottom() - dp(28)
            if (card.height > maxH) {
                val p = card.layoutParams as FrameLayout.LayoutParams
                p.height = maxH
                card.layoutParams = p
            }
        }
    }

    // ---------------------------------------------------------------- 关系图

    private fun openGraph(host: FrameLayout, b: Book, focus: String? = null) {
        val screen = FrameLayout(this).apply {
            setBackgroundColor(PAPER)
            isClickable = true
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        screen.addView(column, FrameLayout.LayoutParams(MATCH, MATCH))
        // 画布、关系卡和边缘小签共用坐标系，裁剪在上下工具栏之间。
        val panel = FrameLayout(this)
        val readingChapter = chapter
        var cutoffChapter = readingChapter
        val list = b.characters.filter { it.revealAt <= cutoffChapter }
        val gv = GraphView(this)
        gv.setData(b, list, cutoffChapter, focus)
        gv.onPick = { id -> showCard(screen, b, id, cutoffChapter) }
        panel.addView(gv, FrameLayout.LayoutParams(MATCH, MATCH))

        // 两行顶栏：退出按钮与缩放按钮分开布局，避免屏宽较窄时重叠。
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), insetTop() + dp(6), dp(14), dp(4))
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cutoffButton = TextView(this).apply {
            text = "截至第 ${cutoffChapter} 章 ▾"
            setTextColor(INK)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), dp(10), dp(8))
        }
        titleRow.addView(cutoffButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        val currentButton = TextView(this).apply {
            text = "回到在读第 $readingChapter 章"
            textSize = 12f
            setTextColor(0xFF235F50.toInt())
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        titleRow.addView(currentButton, LinearLayout.LayoutParams(WRAP, dp(48)))
        titleRow.addView(TextView(this).apply {
            text = "✕"
            contentDescription = "关闭关系图"
            setTextColor(MUTED)
            textSize = 18f
            gravity = Gravity.CENTER
            setOnClickListener { host.removeView(screen) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        head.addView(titleRow, LinearLayout.LayoutParams(MATCH, WRAP))
        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        controlRow.addView(TextView(this).apply {
            text = "《${b.title}》"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(MUTED)
            textSize = 11f
        }, LinearLayout.LayoutParams(0, WRAP, 1f))

        fun zoomBtn(txt: String, fs: Float, onClick: () -> Unit): TextView =
            TextView(this).apply {
                text = txt
                setTextColor(INK)
                textSize = fs
                gravity = Gravity.CENTER
                maxLines = 1
                setOnClickListener { onClick() }
            }
        val pct = TextView(this).apply {
            text = "100%"
            setTextColor(MUTED)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setOnClickListener { gv.resetZoom() }
        }
        gv.onZoomChanged = { pct.text = "${gv.zoomPercent()}%" }
        controlRow.addView(zoomBtn("−", 20f) { gv.zoomOut() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(pct, LinearLayout.LayoutParams(WRAP, dp(48)))
        controlRow.addView(zoomBtn("＋", 17f) { gv.zoomIn() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(zoomBtn("复位", 12f) { gv.resetZoom() }, LinearLayout.LayoutParams(dp(58), dp(48)))
        head.addView(controlRow, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(panel, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // 底部图例
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), insetBottom() + dp(14))
        }
        val items = listOf(
            0xFFB8860B.toInt() to "亲属",
            0xFFD4658A.toInt() to "情感",
            0xFF4A7FB5.toInt() to "朋友",
            0xFF7E5FA3.toInt() to "不和"
        )
        for ((color, label) in items) {
            legend.addView(View(this).apply { background = roundBg(color, 4f) },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(4) })
            legend.addView(TextView(this).apply {
                text = label
                setTextColor(MUTED)
                textSize = 10f
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(10) })
        }
        val counts = TextView(this).apply {
            setTextColor(MUTED)
            textSize = 10f
        }
        legend.addView(counts)
        column.addView(legend, LinearLayout.LayoutParams(MATCH, WRAP))
        fun updateCounts(visible: List<Character>) {
            val ids = visible.map { it.id }.toSet()
            val total = b.relations.count { it.from in ids && it.to in ids && it.at(cutoffChapter) != null }
            counts.text = "${ids.size} 人 · $total 条关系"
        }
        updateCounts(list)
        fun selectChapter(selected: Int) {
            if (selected == cutoffChapter) return
            cutoffChapter = selected
            val visible = b.characters.filter { it.revealAt <= cutoffChapter }
            gv.setData(b, visible, cutoffChapter, null)
            updateCounts(visible)
            cutoffButton.text = "截至第 $cutoffChapter 章 ▾"
            currentButton.visibility = if (selected == readingChapter) View.GONE else View.VISIBLE
        }
        currentButton.setOnClickListener { selectChapter(readingChapter) }
        cutoffButton.setOnClickListener {
            showGraphChapterPicker(screen, b, cutoffChapter, ::selectChapter)
        }

        // ──────────────────────────────────────────────────────────────
        // 点关系标签 → 弹「关系卡」。端点即使在屏外，也一眼看清是谁和谁。
        // 相机拉得进就顺带拉近；拉不进（太长）时用边缘小签指方向。
        // ──────────────────────────────────────────────────────────────

        val relCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
        }
        relCard.elevation = dp(14).toFloat()
        val relLp = FrameLayout.LayoutParams(dp(236), WRAP).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        panel.addView(relCard, relLp)

        fun edgeChip(): TextView = TextView(this).apply {
            setTextColor(PAPER)
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(11), dp(7), dp(11), dp(7))
            visibility = View.GONE
            isClickable = true
            elevation = dp(16).toFloat()
        }
        val chipTop = edgeChip()
        val chipBot = edgeChip()
        val chipTopLp = FrameLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        val chipBotLp = FrameLayout.LayoutParams(WRAP, WRAP).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        panel.addView(chipTop, chipTopLp)
        panel.addView(chipBot, chipBotLp)

        var cardKey: String? = null

        fun hideCardChips() {
            relCard.visibility = View.GONE
            chipTop.visibility = View.GONE
            chipBot.visibility = View.GONE
            cardKey = null
        }

        fun placeCardAndChips(g: GraphView.FocusGeom) {
            val pw = panel.width
            val ph = panel.height
            if (pw <= 0 || ph <= 0) return
            val pad = dp(8)

            // 卡片内容只在「换了一条关系」时重建，相机动画刷新时只挪位置，避免闪
            val key = "${g.from}|${g.to}|${g.label}|${g.kind}"
            if (key != cardKey) {
                cardKey = key
                val kc = kindColor(g.kind)
                val a = b.char(g.from)
                val bb = b.char(g.to)
                // 全书备注可能包含后续情节，末章之前只用当前阶段的说明。
                val relation = b.relations.firstOrNull {
                    (it.from == g.from && it.to == g.to) || (it.from == g.to && it.to == g.from)
                }
                val note = if (cutoffChapter == b.chapters.lastOrNull()?.index) relation?.note.orEmpty()
                    else relation?.at(cutoffChapter)?.type.orEmpty()

                relCard.removeAllViews()
                relCard.background = roundBg(CARD, 16f, LINE)

                val titleRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleRow.addView(View(this).apply { background = roundBg(kc, 4f) },
                    LinearLayout.LayoutParams(dp(9), dp(9)).apply { rightMargin = dp(7) })
                titleRow.addView(TextView(this).apply {
                    text = g.label
                    setTextColor(kc)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                })
                relCard.addView(titleRow, LinearLayout.LayoutParams(WRAP, WRAP))

                fun nameView(c: Character?): TextView = TextView(this).apply {
                    text = c?.short ?: c?.name ?: ""
                    setTextColor(INK)
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                    background = roundBg(0xFFFBF7EE.toInt(), 9f, LINE)
                }
                val pairRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                pairRow.addView(nameView(a), LinearLayout.LayoutParams(0, WRAP, 1f))
                pairRow.addView(View(this).apply { background = roundBg(kc, 2f) },
                    LinearLayout.LayoutParams(dp(22), dp(2)).apply {
                        leftMargin = dp(6); rightMargin = dp(6)
                    })
                pairRow.addView(nameView(bb), LinearLayout.LayoutParams(0, WRAP, 1f))
                relCard.addView(pairRow, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(9)
                })

                if (note.isNotBlank()) {
                    relCard.addView(TextView(this).apply {
                        text = note
                        setTextColor(MUTED)
                        textSize = 12f
                        setLineSpacing(dp(3).toFloat(), 1f)
                    }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(9) })
                }

                val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                fun actBtn(txt: String, primary: Boolean, id: String): TextView =
                    TextView(this).apply {
                        text = txt
                        setTextColor(if (primary) PAPER else INK)
                        textSize = 13f
                        gravity = Gravity.CENTER
                        setPadding(dp(6), dp(9), dp(6), dp(9))
                        background = if (primary) roundBg(INK, 11f) else roundBg(0xFFFBF7EE.toInt(), 11f, LINE)
                        isClickable = true
                        setOnClickListener {
                            gv.clearFocusExternally()
                            showCard(screen, b, id, cutoffChapter)
                        }
                    }
                acts.addView(actBtn("看 ${a?.short ?: a?.name ?: g.from}", false, g.from),
                    LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(4) })
                acts.addView(actBtn("看 ${bb?.short ?: bb?.name ?: g.to}", true, g.to),
                    LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(4) })
                relCard.addView(acts, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(11)
                })
            }

            relCard.measure(
                View.MeasureSpec.makeMeasureSpec(dp(236), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val cw = relCard.measuredWidth
            val chh = relCard.measuredHeight

            fun overlap(l: Int, t: Int): Boolean {
                val r = RectF(l.toFloat(), t.toFloat(), (l + cw).toFloat(), (t + chh).toFloat())
                return listOf(g.aScreen, g.bScreen).any {
                    RectF.intersects(
                        r,
                        RectF(it.left - dp(4), it.top - dp(4), it.right + dp(4), it.bottom + dp(4))
                    )
                }
            }
            val lx = g.labelScreen.x
            val ly = g.labelScreen.y
            val leftOf = { (lx - cw / 2f).toInt().coerceIn(pad, max(pad, pw - cw - pad)) }
            val candY = intArrayOf(
                (ly - chh - dp(14)).toInt(),   // 标签上方
                (ly + dp(14)).toInt(),         // 标签下方
                ph - chh - dp(12),             // 贴底
                dp(12)                         // 贴顶
            )
            var done = false
            for (t0 in candY) {
                val t = t0.coerceIn(pad, max(pad, ph - chh - pad))
                if (!overlap(leftOf(), t)) {
                    relLp.leftMargin = leftOf(); relLp.topMargin = t
                    done = true; break
                }
            }
            if (!done) {
                relLp.leftMargin = leftOf()
                relLp.topMargin = (ph - chh - dp(12)).coerceIn(pad, max(pad, ph - chh - pad))
            }
            relCard.visibility = View.VISIBLE

            // 边缘小签：端点整体在屏外时，在上下缘贴一个「↑/↓ 短名」
            val phF = ph.toFloat()
            val chipX = lx.toInt().coerceIn(dp(80), max(dp(80), pw - dp(80)))
            val aAbove = g.aScreen.bottom <= 0f
            val aBelow = g.aScreen.top >= phF
            val bAbove = g.bScreen.bottom <= 0f
            val bBelow = g.bScreen.top >= phF
            val idAbove = if (aAbove) g.from else if (bAbove) g.to else null
            val idBelow = if (aBelow) g.from else if (bBelow) g.to else null

            if (idAbove != null) {
                val c = b.char(idAbove)
                chipTop.text = "↑ ${c?.short ?: c?.name ?: idAbove}"
                chipTop.background = roundBg(INK, 20f)
                chipTopLp.leftMargin = (chipX - dp(46)).coerceIn(dp(8), max(dp(8), pw - dp(100)))
                chipTopLp.topMargin = dp(10)
                chipTop.visibility = View.VISIBLE
                chipTop.setOnClickListener { gv.centerOnNode(idAbove) }
            } else chipTop.visibility = View.GONE

            if (idBelow != null) {
                val c = b.char(idBelow)
                chipBot.text = "↓ ${c?.short ?: c?.name ?: idBelow}"
                chipBot.background = roundBg(INK, 20f)
                chipBotLp.leftMargin = (chipX - dp(46)).coerceIn(dp(8), max(dp(8), pw - dp(100)))
                chipBotLp.topMargin = ph - dp(44)
                chipBot.visibility = View.VISIBLE
                chipBot.setOnClickListener { gv.centerOnNode(idBelow) }
            } else chipBot.visibility = View.GONE
        }

        gv.onFocus = { g -> placeCardAndChips(g) }
        gv.onClearFocus = { hideCardChips() }

        host.addView(screen, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** 关系图专用截止章节选择器：以独立遮罩叠在图谱上，不改阅读进度。 */
    private fun showGraphChapterPicker(
        graphPanel: FrameLayout,
        b: Book,
        selectedChapter: Int,
        onPick: (Int) -> Unit
    ) {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = roundBg(CARD, 24f)
            setPadding(dp(20), dp(14), dp(20), dp(20))
        }
        val grip = View(this).apply {
            background = roundBg(0xFFE3E3D9.toInt(), 8f)
        }
        sheet.addView(grip, LinearLayout.LayoutParams(dp(48), dp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        })
        val title = TextView(this).apply {
            text = "关系图显示到哪一章？"
            setTextColor(INK)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f))
        heading.addView(TextView(this).apply {
            text = "✕"
            contentDescription = "返回关系图"
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            textSize = 18f
            setOnClickListener { graphPanel.removeView(scrim) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        sheet.addView(heading, LinearLayout.LayoutParams(MATCH, WRAP))
        sheet.addView(TextView(this).apply {
            text = "《${b.title}》 · 累计显示截至所选章节的人物和关系，不改变阅读进度。"
            setTextColor(MUTED)
            textSize = 14f
            setLineSpacing(dp(3).toFloat(), 1f)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(14); bottomMargin = dp(12)
        })
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        var row: LinearLayout? = null
        b.chapters.forEachIndexed { i, ch ->
            if (i % 6 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rows.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                    topMargin = dp(6)
                })
            }
            val active = ch.index == selectedChapter
            val button = TextView(this).apply {
                text = ch.index.toString()
                contentDescription = ch.title
                isSelected = active
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(if (active) PAPER else INK)
                background = roundBg(if (active) 0xFF235F50.toInt() else 0xFFF8F6EF.toInt(), 12f)
                isClickable = true
                setOnClickListener {
                    graphPanel.removeView(scrim)
                    onPick(ch.index)
                }
            }
            row!!.addView(button, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
                leftMargin = dp(3); rightMargin = dp(3)
            })
        }
        val remainder = b.chapters.size % 6
        if (remainder != 0) {
            repeat(6 - remainder) {
                row?.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f).apply {
                    leftMargin = dp(3); rightMargin = dp(3)
                })
            }
        }
        sheet.addView(rows, LinearLayout.LayoutParams(MATCH, WRAP))
        val chapterScroll = ScrollView(this).apply {
            background = roundBg(CARD, 24f)
            clipToOutline = true
            addView(sheet, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        scrim.addView(chapterScroll, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.BOTTOM
            setMargins(dp(8), insetTop() + dp(64), dp(8), dp(8) + insetBottom())
        })
        scrim.setOnClickListener { graphPanel.removeView(scrim) }
        graphPanel.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---------------------------------------------------------------- 切换书籍

    private fun showBookPicker() {
        val host = FrameLayout(this).apply {
            setBackgroundColor(0x33000000)
            setOnClickListener { closeStage() }
        }
        openStage(host)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { host.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(CARD, 18f)
            setPadding(dp(18), dp(16), dp(18), dp(18))
        }
        card.addView(TextView(this).apply {
            text = "在读哪一本？"
            setTextColor(INK)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "换书后，章节进度是各存各的。"
            setTextColor(MUTED)
            textSize = 12f
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

        val books = runCatching { BookStore.list(this) }.getOrDefault(emptyList())
        val curId = book?.id
        for (info in books) {
            val on = info.id == curId
            card.addView(TextView(this).apply {
                text = buildString {
                    append("《").append(info.title).append("》")
                    if (info.author.isNotBlank()) append(" · ").append(info.author).append(" 著")
                    if (info.translator.isNotBlank()) append(" · ").append(info.translator).append(" 译")
                }
                setTextColor(if (on) PAPER else INK)
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = if (on) roundBg(INK, 12f) else roundBg(0x00FFFFFF, 12f, LINE)
                isClickable = true
                setOnClickListener {
                    host.removeView(scrim)
                    switchBook(info.id)
                    closeStage()
                }
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }
        if (books.isEmpty()) {
            card.addView(TextView(this).apply {
                text = "书库里还没有书。"
                setTextColor(MUTED)
                textSize = 14f
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        }

        scrim.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.CENTER
            setMargins(dp(20), 0, dp(20), 0)
        })
        host.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---------------------------------------------------------------- 章节选择

    private fun showChapterPickerDirect() {
        val b = book ?: return
        val host = FrameLayout(this).apply {
            setBackgroundColor(0x33000000)
            setOnClickListener { closeStage() }
        }
        openStage(host)
        showChapterPicker(host, b) { ch ->
            chapter = ch
            saveChapter()
            closeStage()
            toast("已切到${b.chapterTitle(ch)}，再点一次悬浮球")
        }
    }

    private fun showChapterPicker(host: FrameLayout, b: Book, onPick: (Int) -> Unit) {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { host.removeView(this) }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(CARD, 18f)
            setPadding(dp(18), dp(16), dp(18), dp(18))
        }
        card.addView(TextView(this).apply {
            text = "你在读哪一章？"
            setTextColor(INK)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "识别不准时可以手动改，之后会记住。"
            setTextColor(MUTED)
            textSize = 12f
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

        var row: LinearLayout? = null
        b.chapters.forEachIndexed { i, ch ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                card.addView(
                    row,
                    LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) }
                )
            }
            val on = ch.index == chapter
            val btn = TextView(this).apply {
                text = ch.title
                setTextColor(if (on) PAPER else INK)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
                background = if (on) roundBg(INK, 10f) else roundBg(0x00FFFFFF, 10f, LINE)
                isClickable = true
                setOnClickListener {
                    host.removeView(scrim)
                    onPick(ch.index)
                }
            }
            row!!.addView(
                btn,
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
            )
        }

        scrim.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.CENTER
            setMargins(dp(20), 0, dp(20), 0)
        })
        host.addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---------------------------------------------------------------- 提示层

    private fun showMessage(
        title: String,
        body: String,
        actionLabel: String? = null,
        action: (() -> Unit)? = null
    ) {
        val host = FrameLayout(this).apply {
            setBackgroundColor(0x33000000)
            setOnClickListener { closeStage() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(CARD, 18f)
            setPadding(dp(22), dp(20), dp(22), dp(18))
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(INK)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = body
            setTextColor(MUTED)
            textSize = 13f
            setLineSpacing(dp(4).toFloat(), 1f)
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (actionLabel != null && action != null) {
            btns.addView(TextView(this).apply {
                text = actionLabel
                setTextColor(INK)
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, dp(11), 0, dp(11))
                background = roundBg(0x00FFFFFF, 12f, LINE)
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(6) })
        }
        btns.addView(TextView(this).apply {
            text = "知道了"
            setTextColor(PAPER)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(11), 0, dp(11))
            background = roundBg(INK, 12f)
            setOnClickListener { closeStage() }
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(6) })

        card.addView(btns, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        host.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.CENTER
            setMargins(dp(24), 0, dp(24), 0)
        })
        openStage(host)
    }

    // ---------------------------------------------------------------- 长按菜单

    private fun showBallMenu() {
        val host = FrameLayout(this).apply {
            setBackgroundColor(0x33000000)
            setOnClickListener { closeStage() }
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(CARD, 18f)
            setPadding(dp(22), dp(18), dp(22), dp(16))
        }
        card.addView(TextView(this).apply {
            text = "读书伴侣"
            setTextColor(INK)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
        })
        card.addView(TextView(this).apply {
            text = "平时点一下看本页人物，长按就是这里。"
            setTextColor(MUTED)
            textSize = 12f
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })

        val curTitle = book?.title ?: "—"
        card.addView(TextView(this).apply {
            text = "切换书籍（现在：《$curTitle》）"
            setTextColor(INK)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            isClickable = true
            setOnClickListener { showBookPicker() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })

        card.addView(TextView(this).apply {
            text = "收起悬浮球（可用 App 重新打开）"
            setTextColor(INK)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            isClickable = true
            setOnClickListener {
                Diag.log(this@OverlayService, "用户收起悬浮球")
                clearOverlay()
                hideBallQuiet()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean("ball_hidden", true).apply()
                toast("已收起，回 App 里可以再打开")
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        card.addView(TextView(this).apply {
            text = "悬浮球回到默认位置"
            setTextColor(INK)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            isClickable = true
            setOnClickListener {
                Diag.log(this@OverlayService, "用户复位悬浮球位置")
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove("ball_x").remove("ball_y").apply()
                closeStage()
                hideBallQuiet()
                main.postDelayed({ showBall() }, 120)
                toast("已回到默认位置")
            }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        card.addView(TextView(this).apply {
            text = "彻底关闭无障碍服务"
            setTextColor(0xFFB03A2E.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = roundBg(0x00FFFFFF, 12f, LINE)
            isClickable = true
            setOnClickListener { shutDown() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        card.addView(TextView(this).apply {
            text = "取消"
            setTextColor(INK)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = roundBg(INK, 12f)
            isClickable = true
            setOnClickListener { closeStage() }
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })

        host.addView(card, FrameLayout.LayoutParams(MATCH, WRAP).apply {
            gravity = Gravity.CENTER
            setMargins(dp(40), 0, dp(40), 0)
        })
        openStage(host)
    }

    private fun openStage(v: View) {
        hideBallQuiet()
        clearOverlay()
        val p = WindowManager.LayoutParams(
            MATCH, MATCH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        val ok = runCatching { wm.addView(v, p) }.isSuccess
        if (!ok) {
            toast("悬浮层打不开")
            showBall()
            return
        }
        overlay = v
    }

    private fun clearOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    private fun closeStage() {
        clearOverlay()
        showBall()
    }

    // ---------------------------------------------------------------- 小工具

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun screenW(): Int = wm.currentWindowMetrics.bounds.width()

    private fun screenH(): Int = wm.currentWindowMetrics.bounds.height()

    private fun insetTop(): Int = runCatching {
        wm.currentWindowMetrics.windowInsets
            .getInsets(android.view.WindowInsets.Type.statusBars()).top
    }.getOrDefault(0)

    private fun insetBottom(): Int = runCatching {
        wm.currentWindowMetrics.windowInsets
            .getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
    }.getOrDefault(0)

    private fun roundBg(color: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(LINE)
    }

    private fun kindColor(kind: String): Int = when (kind) {
        "kin" -> 0xFFB8860B.toInt()
        "love" -> 0xFFD4658A.toInt()
        "friend" -> 0xFF4A7FB5.toInt()
        "bad" -> 0xFF7E5FA3.toInt()
        "harm" -> 0xFFB03A2E.toInt()
        else -> 0xFF9A8F80.toInt()
    }

    private fun chip(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        setTextColor(PAPER)
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = roundBg(INK, 20f)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun toast(s: String) {
        main.post {
            runCatching { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
        }
    }

    /** 章节进度按书各存各的；老版本只有一个全局 "chapter"，只对原来那本（围城）回退一次 */
    private fun loadChapter(): Int {
        val id = book?.id ?: return 1
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        val v = p.getInt("chapter_$id", -1)
        if (v > 0) return v
        if (id == BookStore.DEFAULT_ID) {
            val legacy = p.getInt("chapter", -1)
            if (legacy > 0) return legacy
        }
        return 1
    }

    private fun saveChapter() {
        val id = book?.id ?: return
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("chapter_$id", chapter).apply()
    }

    /** 切书：只改当前书指针，重新加载数据和这本书自己的章节进度 */
    private fun switchBook(id: String) {
        val cur = book
        if (cur?.id == id) {
            toast("现在就在读《${cur.title}》")
            return
        }
        val nb = runCatching { BookStore.load(this, id) }.getOrNull()
        if (nb == null) {
            toast("这本书的数据读不出来")
            return
        }
        BookStore.setCurrent(this, id)
        book = nb
        chapter = loadChapter()
        Diag.log(this, "切换书籍 -> ${nb.id}")
        toast("已切到《${nb.title}》")
    }
}
