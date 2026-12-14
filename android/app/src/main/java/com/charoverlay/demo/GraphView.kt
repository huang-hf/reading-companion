package com.charoverlay.demo

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 阶段泳道关系图（① 方案）。
 *
 * 6 个人生阶段各一张圆角卡片，阶段内人物按关系条数横向排列、每行 3 人。
 * 同阶段的关系写关系标签；跨阶段的长线默认压暗、也不写标签（点某个人后才亮），
 * 这样整张图不会被穿堂线切碎。
 *
 * 支持双指缩放 / 拖动平移，以及外部的「−/＋/复位」（[zoomIn]/[zoomOut]/[resetZoom]）。
 * 画布按手机逻辑宽度设计，所见即所得，所以默认 100% 就是最佳可读大小。
 */
class GraphView(context: Context) : View(context) {

    private class Node(val c: Character, val rect: RectF)

    private class Edge(
        val a: RectF,
        val b: RectF,
        val label: String,
        val kind: String,
        val strong: Boolean,
        val cross: Boolean,
        val fromId: String,
        val toId: String,
        /** 标签画出来的位置（点标签用），空表示这次没画标签 */
        var labelBox: RectF? = null
    )

    private class Band(
        val index: Int,
        val title: String,
        val sub: String,
        val rect: RectF,
        val alt: Boolean
    )

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private var book: Book? = null
    private var chars: List<Character> = emptyList()
    private var chapter = 1
    private var focusId: String? = null

    /** 点中某条关系标签后，只点亮它的两端（fromId to toId） */
    private var focusPair: Pair<String, String>? = null

    private var padTop = 0f
    private var padBottom = 0f

    private val nodes = ArrayList<Node>()
    private val edges = ArrayList<Edge>()
    private val bands = ArrayList<Band>()
    private val placedLabels = ArrayList<RectF>()

    private var contentH = 0f

    // ---- 缩放 / 平移：screen = content * zoom + pan
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private val minZoom = 0.5f
    private val maxZoom = 3f

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    private var pinching = false
    private var startDist = 1f
    private var startZoom = 1f
    private var lastMidX = 0f
    private var lastMidY = 0f

    var onPick: ((String) -> Unit)? = null

    /**
     * 点中某条关系标签后回传的「观测数据」（坐标都已是本 View 的屏幕坐标）：
     * 标签中心、两个端点的框，以及这次相机有没有真的把两端都拉进视野。
     * 用它来决定弹出关系卡、还要不要补「边缘小签」。
     */
    class FocusGeom(
        val from: String,
        val to: String,
        val label: String,
        val kind: String,
        val labelScreen: PointF,
        val aScreen: RectF,
        val bScreen: RectF,
        /** 相机缩放已经到「最小可读」还是放不下两端 */
        val tooFar: Boolean
    )

    /** 点中标签：回传聚焦几何，交由外部画关系卡 / 小签。 */
    var onFocus: ((FocusGeom) -> Unit)? = null

    /** 取消标签高亮（点到空白 / 再点同一个标签）。 */
    var onClearFocus: (() -> Unit)? = null

    /** 缩放变化时回调，用来刷新「100%」那行字。 */
    var onZoomChanged: (() -> Unit)? = null

    /** 低于这个缩放，字就看不清了：相机拉到这就停，改用关系卡/小签兜底。 */
    private val minReadableZoom = 0.62f

    // ------------------------------------------------------------ 画笔（配色对齐预览页）

    private val bandFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bandStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3DACB.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f * d
    }
    private val bandTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F1C18.toInt()
        textSize = 14f * sp
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bandBadgeNum = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF6F1E7.toInt()
        textSize = 11f * sp
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bandBadgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F1C18.toInt(); style = Paint.Style.FILL
    }
    private val bandSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFA09484.toInt()
        textSize = 11f * sp
        textAlign = Paint.Align.RIGHT
    }
    private val nodeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFDF8.toInt(); style = Paint.Style.FILL
    }
    private val nodeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3DACB.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.3f * d
    }
    private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1F1C18.toInt()
        textSize = 13.5f * sp
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6B6257.toInt()
        textSize = 11.5f * sp
        textAlign = Paint.Align.CENTER
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFBF7EE.toInt() }
    private val labelStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3DACB.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.8f * d
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
    }

    // ------------------------------------------------------------ 外部接口

    fun setInsets(top: Float, bottom: Float) {
        padTop = top
        padBottom = bottom
        if (zoom == 1f && panY == 0f) panY = padTop
        clampPan()
        invalidate()
    }

    fun setData(b: Book, list: List<Character>, ch: Int, focus: String?) {
        clearFocusExternally()
        book = b
        chars = list
        chapter = ch
        focusId = focus
        focusPair = null
        build()
        clampPan()
        invalidate()
    }

    fun zoomIn() = zoomBy(1.25f)

    fun zoomOut() = zoomBy(0.8f)

    fun resetZoom() {
        clearFocusExternally()
        zoom = 1f
        panX = 0f
        panY = padTop
        clampPan()
        onZoomChanged?.invoke()
        invalidate()
    }

    fun zoomPercent(): Int = Math.round(zoom * 100f)

    private fun zoomBy(f: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val kx = (cx - panX) / zoom
        val ky = (cy - panY) / zoom
        zoom = (zoom * f).coerceIn(minZoom, maxZoom)
        panX = cx - kx * zoom
        panY = cy - ky * zoom
        clampPan()
        onZoomChanged?.invoke()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        build()
        clampPan()
    }

    // ------------------------------------------------------------ 布局

    private fun deg(b: Book, id: String): Int =
        b.relations.count { (it.from == id || it.to == id) && it.at(chapter) != null }

    private fun build() {
        nodes.clear()
        edges.clear()
        bands.clear()
        contentH = 0f
        val b = book ?: return
        if (width <= 0 || height <= 0 || chars.isEmpty()) return

        val m = 14f * d
        val ph = 13f * d
        val per = 3
        val nh = 42f * d
        val gx = 9f * d
        val gy = 40f * d
        val head = 42f * d
        val bandGap = 12f * d

        val w = width.toFloat()
        val nw = min(112f * d, (w - m * 2 - ph * 2 - (per - 1) * gx) / per)

        val stages = if (b.stages.isNotEmpty()) b.stages.sortedBy { it.index }
        else chars.map { it.stage }.distinct().sorted()
            .map { Stage(it, b.chapterTitle(it), "") }

        var y = 0f
        var si = 0
        val bandOf = HashMap<String, Int>()
        for (c in chars) bandOf[c.id] = c.stage

        for (st in stages) {
            val grp = chars.filter { it.stage == st.index }
            if (grp.isEmpty()) continue
            val rows = ceil(grp.size / per.toFloat()).toInt()
            val h = head + rows * nh + (rows - 1) * gy + ph * 2
            val rect = RectF(m, y, w - m, y + h)
            bands.add(Band(st.index, st.title, st.sub, rect, si % 2 == 1))
            si++

            val sorted = grp.sortedByDescending { deg(b, it.id) }
            for (r in 0 until rows) {
                val from = r * per
                val to = min(from + per, sorted.size)
                if (from >= to) break
                val row = sorted.subList(from, to)
                val k = row.size
                val total = k * nw + (k - 1) * gx
                val x0 = (w - total) / 2f
                val ny = y + head + ph + r * (nh + gy)
                row.forEachIndexed { i, c ->
                    val nx = x0 + i * (nw + gx)
                    nodes.add(Node(c, RectF(nx, ny, nx + nw, ny + nh)))
                }
            }
            y += h + bandGap
        }
        contentH = y + 6f * d

        for (r in b.relations) {
            val p = r.at(chapter) ?: continue
            val na = nodes.firstOrNull { it.c.id == r.from } ?: continue
            val nb = nodes.firstOrNull { it.c.id == r.to } ?: continue
            val strong = p.kind == "kin" || p.kind == "love" ||
                p.kind == "bad" || p.kind == "harm"
            val cross = bandOf[r.from] != bandOf[r.to]
            edges.add(
                Edge(na.rect, nb.rect, p.label, p.kind, strong, cross, r.from, r.to)
            )
        }
    }

    // ------------------------------------------------------------ 缩放 / 平移 约束

    private fun scaledH(): Float = contentH * zoom

    private fun clampPan() {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = w * zoom
        panX = if (sw <= w) (w - sw) / 2f else panX.coerceIn(w - sw, 0f)

        val sh = scaledH()
        val viewH = h - padBottom
        panY = if (sh <= viewH - padTop) padTop else panY.coerceIn(min(padTop, viewH - sh), padTop)
    }

    // ------------------------------------------------------------ 绘制

    private fun colorFor(kind: String): Int = when (kind) {
        "kin" -> 0xFFB8860B.toInt()
        "love" -> 0xFFD4658A.toInt()
        "friend" -> 0xFF4A7FB5.toInt()
        "bad" -> 0xFF7E5FA3.toInt()
        "harm" -> 0xFFB03A2E.toInt()
        else -> 0xFF9A8F80.toInt()
    }

    /** 标签沿着连线找一个不压住人物框、也不压住别的标签的位置；找不到就不画。 */
    private fun placeLabel(ca: RectF, cb: RectF, text: String): Triple<Float, Float, RectF>? {
        val tw = labelPaint.measureText(text)
        val w = tw + 16f * d
        val h = 18f * d
        val ax = ca.centerX(); val ay = ca.centerY()
        val bx = cb.centerX(); val by = cb.centerY()
        val nx = -(by - ay); val ny = (bx - ax)
        val nlen = hypot(nx, ny).takeIf { it > 0.01f } ?: 1f
        val ux = nx / nlen; val uy = ny / nlen
        // 净空由人物框的半高算出来，否则标签会顶着自己的框，一个也放不下
        val clear = min(ca.height(), cb.height()) / 2f + 17f * d
        val gaps = floatArrayOf(clear, clear + 10f * d, clear + 20f * d, clear + 34f * d)
        // 端点附近也试：跨阶段的长线中点常落在中间那张卡片的字堆里，只有靠两端才空
        val ts = floatArrayOf(0.5f, 0.24f, 0.76f, 0.34f, 0.66f, 0.12f, 0.88f)
        for (t in ts) {
            val px = ax + (bx - ax) * t
            val py = ay + (by - ay) * t
            for (g in gaps) {
                for (sign in intArrayOf(1, -1)) {
                    val cx = px + ux * g * sign
                    val cy = py + uy * g * sign
                    val box = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                    if (box.left < 4f * d || box.right > width - 4f * d) continue
                    if (nodes.any { RectF.intersects(RectF(it.rect.left - 2f * d, it.rect.top - 2f * d, it.rect.right + 2f * d, it.rect.bottom + 2f * d), box) }) continue
                    if (bands.any { RectF.intersects(RectF(it.rect.left + 14f * d, it.rect.top + 10f * d, it.rect.right - 14f * d, it.rect.top + 34f * d), box) }) continue
                    if (placedLabels.any { RectF.intersects(it, box) }) continue
                    placedLabels.add(box)
                    return Triple(cx, cy + 4.2f * d, box)
                }
            }
            // 靠两端时再给「正好落在线上」一个机会
            if (t <= 0.24f || t >= 0.76f) {
                val box = RectF(px - w / 2f, py - h / 2f, px + w / 2f, py + h / 2f)
                if (box.left >= 4f * d && box.right <= width - 4f * d &&
                    nodes.none { RectF.intersects(RectF(it.rect.left - 2f * d, it.rect.top - 2f * d, it.rect.right + 2f * d, it.rect.bottom + 2f * d), box) } &&
                    bands.none { RectF.intersects(RectF(it.rect.left + 14f * d, it.rect.top + 10f * d, it.rect.right - 14f * d, it.rect.top + 34f * d), box) } &&
                    placedLabels.none { RectF.intersects(it, box) }
                ) {
                    placedLabels.add(box)
                    return Triple(px, py + 4.2f * d, box)
                }
            }
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        placedLabels.clear()
        canvas.save()
        canvas.translate(panX, panY)
        canvas.scale(zoom, zoom)

        // 1) 阶段卡片底
        for (p in bands) {
            bandFill.color = if (p.alt) 0xFFFBF7EE.toInt() else 0xFFFFFDF8.toInt()
            canvas.drawRoundRect(p.rect, 18f * d, 18f * d, bandFill)
            canvas.drawRoundRect(p.rect, 18f * d, 18f * d, bandStroke)
        }

        // 聚焦：点人时点亮他那一圈；点标签时只点亮这一条关系的两端
        val focus = focusId
        val pair = focusPair
        val near = HashSet<String>()
        if (focus != null) {
            near.add(focus)
            for (e in edges) {
                if (e.fromId == focus) near.add(e.toId)
                if (e.toId == focus) near.add(e.fromId)
            }
        }

        // 2) 连线 + 标签（同阶段先算，标签优先占位）
        // 点中的那条关系排最前，保证它的标签一定能抢到位置
        val ordered = edges.sortedWith(
            compareBy(
                { if (pair != null && (it.fromId == pair.first || it.fromId == pair.second) &&
                    (it.toId == pair.first || it.toId == pair.second)) 0 else 1 },
                { if (it.cross) 1 else 0 }
            )
        )
        for (e in ordered) {
            e.labelBox = null
            val lit = when {
                pair != null -> e.fromId in pair.toList() && e.toId in pair.toList()
                focus != null -> e.fromId in near && e.toId in near
                else -> true
            }
            val isFocusedEdge = pair != null &&
                e.fromId in pair.toList() && e.toId in pair.toList()
            linePaint.color = colorFor(e.kind)
            linePaint.alpha = when {
                pair != null -> if (isFocusedEdge) 255 else 24
                !lit -> 26
                e.cross -> 41
                e.strong -> 235
                else -> 140
            }
            linePaint.strokeWidth = when {
                isFocusedEdge -> 2.6f * d
                pair != null -> 0.8f * d
                !lit -> 0.8f * d
                e.cross -> 0.85f * d
                e.strong -> 1.8f * d
                else -> 1.15f * d
            }
            linePaint.pathEffect =
                if (e.kind == "bad" || e.kind == "harm")
                    DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
                else null

            val sameRow = abs(e.a.centerY() - e.b.centerY()) < 1f * d
            val path = Path()
            if (sameRow) {
                val mx = (e.a.centerX() + e.b.centerX()) / 2f
                path.moveTo(e.a.centerX(), e.a.centerY())
                path.quadTo(mx, e.a.centerY() - 24f * d, e.b.centerX(), e.b.centerY())
            } else {
                val dir = if (e.a.centerX() <= e.b.centerX()) -1f else 1f
                val bl = 30f * d
                path.moveTo(e.a.centerX(), e.a.centerY())
                path.cubicTo(
                    e.a.centerX() + bl * dir, e.a.centerY() + (e.b.centerY() - e.a.centerY()) * 0.18f,
                    e.b.centerX() + bl * dir, e.b.centerY() - (e.b.centerY() - e.a.centerY()) * 0.18f,
                    e.b.centerX(), e.b.centerY()
                )
            }
            canvas.drawPath(path, linePaint)

            val showLabel = e.label.isNotBlank() && when {
                pair != null -> true                       // 点中一对后，其余标签保留（压暗），方便再点
                focus != null -> lit
                else -> true                               // 跨阶段的也画（压暗、可点），否则「端点在屏外」的那条根本点不到
            }
            if (!showLabel) continue
            val place = placeLabel(e.a, e.b, e.label) ?: continue
            e.labelBox = RectF(place.third)

            val hot = isFocusedEdge
            // 没聚焦时，跨阶段的标签压暗（提示「这条是长线」）；聚焦后只亮选中的那条
            val dimLabel = when {
                pair != null -> !hot
                focus != null -> !lit
                else -> e.cross
            }
            if (hot) {
                // 点中的这条关系：标签描上关系色 + 外圈一层同色微光，与其余全灰拉开距离
                val glow = RectF(place.third)
                glow.inset(-3f * d, -3f * d)
                labelBg.color = colorFor(e.kind)
                labelBg.alpha = 70
                canvas.drawRoundRect(glow, 10f * d, 10f * d, labelBg)
            }
            labelBg.color = 0xFFFBF7EE.toInt()
            labelBg.alpha = if (dimLabel) 70 else 255
            labelPaint.color = if (hot) colorFor(e.kind) else 0xFF6B6257.toInt()
            labelPaint.alpha = if (dimLabel) 110 else 255
            labelStroke.color = if (hot) colorFor(e.kind) else 0xFFE3DACB.toInt()
            labelStroke.alpha = if (dimLabel) 70 else 255
            labelStroke.strokeWidth = if (hot) 1.6f * d else 0.8f * d
            labelStroke.strokeWidth = if (hot) 1.6f * d else 0.8f * d

            canvas.drawRoundRect(place.third, 9f * d, 9f * d, labelBg)
            canvas.drawRoundRect(place.third, 9f * d, 9f * d, labelStroke)
            canvas.drawText(e.label, place.first, place.second, labelPaint)
        }

        // 3) 人物
        for (n in nodes) {
            val focused = n.c.id == focusId
            val inPair = pair != null && (n.c.id == pair.first || n.c.id == pair.second)
            val dim = when {
                pair != null -> !inPair
                focus != null -> n.c.id !in near
                else -> false
            }
            val highlight = focused || inPair
            val alpha = if (dim) 82 else 255
            nodeFill.alpha = alpha
            nodeStroke.color = if (highlight) 0xFF1F1C18.toInt() else 0xFFE3DACB.toInt()
            nodeStroke.strokeWidth = if (inPair) 2.6f * d else 1.3f * d
            nodeStroke.alpha = if (inPair) 255 else alpha
            nodeFill.color = if (highlight) 0xFF1F1C18.toInt() else 0xFFFFFDF8.toInt()
            namePaint.color = when {
                highlight -> 0xFFF6F1E7.toInt()
                dim -> 0xFFBBB2A4.toInt()
                else -> 0xFF1F1C18.toInt()
            }
            namePaint.alpha = alpha
            canvas.drawRoundRect(n.rect, n.rect.height() / 2f, n.rect.height() / 2f, nodeFill)
            canvas.drawRoundRect(n.rect, n.rect.height() / 2f, n.rect.height() / 2f, nodeStroke)
            val baseline = n.rect.centerY() - (namePaint.ascent() + namePaint.descent()) / 2f
            canvas.drawText(n.c.short ?: n.c.name, n.rect.centerX(), baseline, namePaint)
        }

        // 4) 阶段卡头
        for (p in bands) {
            val bz = p.rect.top + 14f * d
            val badge = RectF(p.rect.left + 16f * d, bz, p.rect.left + 35f * d, bz + 19f * d)
            canvas.drawRoundRect(badge, 6.5f * d, 6.5f * d, bandBadgeBg)
            canvas.drawText(
                p.index.toString(), badge.centerX(),
                badge.centerY() - (bandBadgeNum.ascent() + bandBadgeNum.descent()) / 2f,
                bandBadgeNum
            )
            val titleY = p.rect.top + 28.5f * d
            canvas.drawText(p.title, p.rect.left + 43f * d, titleY, bandTitle)
            if (p.sub.isNotEmpty()) {
                canvas.drawText(p.sub, p.rect.right - 16f * d, titleY, bandSub)
            }
        }

        canvas.restore()
    }

    // ------------------------------------------------------------ 交互

    private fun viewToContentX(x: Float): Float = (x - panX) / zoom

    private fun viewToContentY(y: Float): Float = (y - panY) / zoom

    // ------------------------------------------------------------ 聚焦一条关系

    private var anim: ValueAnimator? = null
    private var focusedEdge: Edge? = null

    /** 每次换动画就 +1；旧动画被取消时 onAnimationEnd 仍会触发，用它来丢弃过期回调。 */
    private var animGen = 0

    private fun cancelAnim() {
        animGen++
        anim?.cancel()
        anim = null
    }

    /** 点中一条关系：点亮两端，并尝试把「两端 + 标签」一起拉进视野。 */
    private fun focusOn(e: Edge) {
        cancelAnim()
        focusPair = Pair(e.fromId, e.toId)
        focusedEdge = e
        invalidate()
        val labelCenterX = e.labelBox?.centerX() ?: (e.a.centerX() + e.b.centerX()) / 2f
        val labelCenterY = e.labelBox?.centerY() ?: (e.a.centerY() + e.b.centerY()) / 2f
        frameOn(e, labelCenterX, labelCenterY)
    }

    private fun closeFocus() {
        cancelAnim()
        focusPair = null
        focusedEdge = null
        invalidate()
        onClearFocus?.invoke()
    }

    /** 供外部（关系卡上的按钮）主动取消高亮。 */
    fun clearFocusExternally() {
        if (focusPair != null) closeFocus()
    }

    /** 用当前位姿重新播报聚焦几何（相机动画结束后刷新关系卡 / 边缘小签的位置）。 */
    fun refreshFocusGeom() {
        val e = focusedEdge ?: return
        emitFocus(e, zoom, panX, panY, false)
    }

    /** 把相机移到某个人身上（点边缘小签用）。 */
    fun centerOnNode(id: String) {
        val n = nodes.firstOrNull { it.c.id == id } ?: return
        cancelAnim()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = max(zoom, 1f)
        var tx = w / 2f - n.rect.centerX() * s
        var ty = h / 2f - n.rect.centerY() * s
        val sw = w * s
        if (sw <= w) tx = (w - sw) / 2f else tx = tx.coerceIn(w - sw, 0f)
        val sh = contentH * s
        val viewH = h - padBottom
        if (sh <= viewH - padTop) ty = padTop else ty = ty.coerceIn(min(padTop, viewH - sh), padTop)
        animateTo(s, tx, ty)
        onZoomChanged?.invoke()
    }

    /** 相机缓动到「刚好框住两端 + 标签」的位姿；缩到最小可读就停，此时报告 tooFar。 */
    private fun frameOn(e: Edge, lx: Float, ly: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val lpad = 30f * d
        val tpad = 16f * d
        val x0 = min(e.a.left, min(e.b.left, lx - lpad))
        val x1 = max(e.a.right, max(e.b.right, lx + lpad))
        val y0 = min(e.a.top, min(e.b.top, ly - tpad))
        val y1 = max(e.a.bottom, max(e.b.bottom, ly + tpad))

        val pad = 56f * d
        val need = min((w - 2 * pad) / (x1 - x0).coerceAtLeast(1f),
            (h - 2 * pad) / (y1 - y0).coerceAtLeast(1f))
        val tooFar = need < minReadableZoom

        // 两端离得太远：缩到最小可读也框不下。这时不硬缩（拉远反而更糊、还容易看丢），
        // 相机原地不动，靠关系卡 + 边缘小签兜底。
        if (tooFar) {
            cancelAnim()
            emitFocus(e, zoom, panX, panY, true)
            onZoomChanged?.invoke()
            return
        }
        val s = need.coerceIn(minReadableZoom, maxZoom)

        val cx = (x0 + x1) / 2f
        val cy = (y0 + y1) / 2f
        var tx = w / 2f - cx * s
        var ty = h / 2f - cy * s

        // 和 clampPan 同规则：内容比视口小就居中，否则夹在边界内
        val sw = w * s
        if (sw <= w) tx = (w - sw) / 2f else tx = tx.coerceIn(w - sw, 0f)
        val sh = contentH * s
        val viewH = h - padBottom
        if (sh <= viewH - padTop) ty = padTop
        else ty = ty.coerceIn(min(padTop, viewH - sh), padTop)

        // 等相机落定再播报几何，关系卡 / 小签才不会先出现在旧位置再跳一下
        animateTo(s, tx, ty) { emitFocus(e, s, tx, ty, tooFar) }
        onZoomChanged?.invoke()
    }

    private fun animateTo(s: Float, tx: Float, ty: Float, onDone: (() -> Unit)? = null) {
        val s0 = zoom; val x0 = panX; val y0 = panY
        if (abs(s - s0) < 1e-4f && abs(tx - x0) < 0.5f && abs(ty - y0) < 0.5f) {
            zoom = s; panX = tx; panY = ty; invalidate()
            onDone?.invoke()
            return
        }
        val generation = animGen
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedFraction
                zoom = s0 + (s - s0) * t
                panX = x0 + (tx - x0) * t
                panY = y0 + (ty - y0) * t
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (generation != animGen) return
                    onZoomChanged?.invoke()
                    onDone?.invoke()
                }
            })
            start()
        }
    }

    private fun emitFocus(e: Edge, s: Float, tx: Float, ty: Float, tooFar: Boolean) {
        val lc = e.labelBox?.let { PointF(it.centerX(), it.centerY()) }
            ?: PointF((e.a.centerX() + e.b.centerX()) / 2f, (e.a.centerY() + e.b.centerY()) / 2f)
        val ls = PointF(lc.x * s + tx, lc.y * s + ty)
        val aS = RectF(
            e.a.left * s + tx, e.a.top * s + ty,
            e.a.right * s + tx, e.a.bottom * s + ty
        )
        val bS = RectF(
            e.b.left * s + tx, e.b.top * s + ty,
            e.b.right * s + tx, e.b.bottom * s + ty
        )
        onFocus?.invoke(FocusGeom(e.fromId, e.toId, e.label, e.kind, ls, aS, bS, tooFar))
    }

    override fun onDetachedFromWindow() {
        cancelAnim()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                lastX = e.x; lastY = e.y
                moved = false; pinching = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.pointerCount >= 2) {
                    pinching = true; moved = true
                    startDist = max(1f, dist(e))
                    startZoom = zoom
                    lastMidX = midX(e); lastMidY = midY(e)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinching && e.pointerCount >= 2) {
                    val mx = midX(e); val my = midY(e)
                    val kx = (mx - panX) / zoom
                    val ky = (my - panY) / zoom
                    zoom = (startZoom * (dist(e) / startDist)).coerceIn(minZoom, maxZoom)
                    panX = mx - kx * zoom
                    panY = my - ky * zoom
                    panX += mx - lastMidX
                    panY += my - lastMidY
                    lastMidX = mx; lastMidY = my
                    clampPan()
                    onZoomChanged?.invoke()
                    invalidate()
                    return true
                }
                if (abs(e.x - downX) > 8f * d || abs(e.y - downY) > 8f * d) moved = true
                if (moved) {
                    panX += e.x - lastX
                    panY += e.y - lastY
                    clampPan()
                    invalidate()
                }
                lastX = e.x; lastY = e.y
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val remain = if (e.actionIndex == 0) 1 else 0
                if (e.pointerCount - 1 < 2) pinching = false
                lastX = e.getX(remain); lastY = e.getY(remain)
                downX = lastX; downY = lastY
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    val cx = viewToContentX(e.x)
                    val cy = viewToContentY(e.y)
                    // 1) 先判标签（标签小、又压在别的东西上，优先给它；外扩 6dp 容错）
                    val hitEdge = edges.firstOrNull { ed ->
                        val lb = ed.labelBox
                        if (lb == null) false
                        else RectF(
                            lb.left - 6f * d, lb.top - 6f * d,
                            lb.right + 6f * d, lb.bottom + 6f * d
                        ).contains(cx, cy)
                    }
                    if (hitEdge != null) {
                        val from = hitEdge.fromId
                        val to = hitEdge.toId
                        val same = focusPair != null &&
                            ((focusPair!!.first == from && focusPair!!.second == to) ||
                                (focusPair!!.first == to && focusPair!!.second == from))
                        // 同一个标签再点一下 = 取消；点了另一个标签 = 换成它
                        if (same) {
                            closeFocus()
                        } else {
                            focusOn(hitEdge)
                        }
                        return true
                    }
                    // 2) 再判人物；点到空白则取消标签高亮
                    for (n in nodes) {
                        if (n.rect.contains(cx, cy)) {
                            if (focusPair != null) closeFocus()
                            onPick?.invoke(n.c.id)
                            return true
                        }
                    }
                    if (focusPair != null) closeFocus()
                }
                return true
            }
        }
        return true
    }

    private fun dist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return hypot(dx, dy)
    }

    private fun midX(e: MotionEvent): Float = (e.getX(0) + e.getX(1)) / 2f

    private fun midY(e: MotionEvent): Float = (e.getY(0) + e.getY(1)) / 2f
}
