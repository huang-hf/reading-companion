package com.charoverlay.demo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var dataText: TextView
    private lateinit var sourceText: TextView
    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var btnReset: Button
    private lateinit var btnUpdate: Button

    private val pickPackage = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching { BookStore.import(this, uri) }
            .onSuccess { b ->
                toast("已导入《${b.title}》v${b.version} · ${b.characters.size} 人")
                refreshData()
            }
            .onFailure { toast("导入失败：${it.message}") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        statusHint = findViewById(R.id.statusHint)
        dataText = findViewById(R.id.dataText)
        sourceText = findViewById(R.id.sourceText)
        btnReset = findViewById(R.id.btnReset)
        btnUpdate = findViewById(R.id.btnUpdate)

        findViewById<Button>(R.id.btnOpen).setOnClickListener { onMainButton() }
        findViewById<Button>(R.id.btnDiag).setOnClickListener { showDiag() }

        btnUpdate.setOnClickListener { checkUpdates() }

        findViewById<Button>(R.id.btnImport).setOnClickListener {
            runCatching {
                pickPackage.launch(arrayOf("application/json", "text/plain", "*/*"))
            }.onFailure { toast("打不开文件选择器") }
        }

        findViewById<Button>(R.id.btnPaste).setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            if (text.isNullOrBlank()) {
                toast("剪贴板是空的")
                return@setOnClickListener
            }
            runCatching { BookStore.importText(this, text) }
                .onSuccess { b ->
                    toast("已导入《${b.title}》v${b.version} · ${b.characters.size} 人 · ${b.relations.size} 条关系")
                    refreshData()
                }
                .onFailure { toast("导入失败：${it.message}") }
        }

        btnReset.setOnClickListener {
            BookStore.reset(this)
            toast("已恢复内置数据")
            refreshData()
        }

        sourceText.setOnClickListener { editSource() }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshData()
    }

    // ------------------------------------------------------------ 状态

    /**
     * 无障碍是否开着。
     * 以系统设置里的启用列表为准（最可靠），再看服务进程是否真的活着。
     * 不用服务自己写的标记做兜底 —— 开关被撤销后那个标记是过期的，会误报「已开启」。
     */
    private fun serviceOn(): Boolean {
        if (OverlayService.alive) return true
        return readEnabledFromSettings()
    }

    /** 直接读系统设置里的启用列表，比 AccessibilityManager 可靠 */
    private fun readEnabledFromSettings(): Boolean {
        val expected = ComponentName(this, OverlayService::class.java).flattenToString()
        val raw = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        if (raw.isNullOrBlank()) return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(raw)
        for (s in splitter) {
            if (s.equals(expected, ignoreCase = true)) return true
            if (s.startsWith("$packageName/")) return true
        }
        return false
    }

    private fun ballHidden(): Boolean =
        getSharedPreferences("char_overlay", MODE_PRIVATE).getBoolean("ball_hidden", false)

    private fun onMainButton() {
        val on = serviceOn()
        when {
            // 服务开着但悬浮球被收起了：点一下放回来，不碰系统设置
            on && OverlayService.instance != null && ballHidden() -> {
                OverlayService.instance?.reShowBall()
                refreshStatus()
            }
            on -> toast("服务已开启，悬浮球在屏幕上")
            else -> runCatching {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
    }

    private fun refreshStatus() {
        val on = serviceOn()
        statusText.text = if (on) "无障碍服务：已开启 ✓" else "无障碍服务：未开启"
        val btn = findViewById<Button>(R.id.btnOpen)
        btn.text = when {
            !on -> "去开启无障碍服务"
            ballHidden() -> "重新显示悬浮球"
            else -> "悬浮球已显示"
        }
        statusHint.text = when {
            !on ->
                "悬浮球靠无障碍服务才能浮在别的 App 上面。开关一次系统会一直记着。\n" +
                    "如果系统老是自动关掉它：小米/红米去「设置→应用设置→读书伴侣→省电策略」设为无限制；" +
                    "华为/荣耀去「应用启动管理」里关掉自动管理；OPPO/vivo 同类设置里允许后台运行、加锁。"
            OverlayService.instance == null ->
                "系统里是开着的，但服务还没连上，通常等一两秒会自己起来。"
            else -> "一切正常。"
        }
    }

    // ------------------------------------------------------------ 自检

    private fun showDiag() {
        val on = serviceOn()
        val lines = ArrayList<String>()
        lines.add("包名：$packageName")
        lines.add("机型：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        lines.add("无障碍：${if (on) "已开启" else "未开启"}")
        lines.add("系统设置里读到：${if (readEnabledFromSettings()) "有" else "没有"}")
        lines.add("服务存活：${OverlayService.alive}")
        lines.add("悬浮球：${if (ballHidden()) "已收起" else "显示中"}")
        lines.add("数据版本：v${runCatching { BookStore.load(this).version }.getOrDefault(-1)}")
        val pref = getSharedPreferences("char_overlay", MODE_PRIVATE)
        val at = pref.getLong("service_connected_at", 0L)
        if (at > 0) lines.add("服务最近连接：${java.util.Date(at)}")
        lines.add("")
        lines.add("— 事件 —")
        lines.addAll(Diag.tail(this, 15))

        val body = lines.joinToString("\n")
        AlertDialog.Builder(this)
            .setTitle("自检")
            .setMessage(body)
            .setPositiveButton("复制") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("diag", body))
                toast("已复制，发给我就行")
            }
            .setNeutralButton("清空记录") { _, _ ->
                Diag.clear(this)
                toast("已清空")
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    // ------------------------------------------------------------ 更新

    private fun checkUpdates() {
        val ctx = this
        btnUpdate.isEnabled = false
        btnUpdate.text = "正在检查…"

        Thread {
            val b = runCatching { BookStore.load(ctx) }.getOrNull()
            val outcome = runCatching { b?.let { UpdateChecker.check(ctx, it.id, it.version) } }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                btnUpdate.isEnabled = true
                btnUpdate.text = "检查更新"
                if (b == null) {
                    toast("读取当前书籍失败，请重新选择书籍后再试")
                    return@runOnUiThread
                }
                if (BookStore.currentId(ctx) != b.id) return@runOnUiThread
                outcome.onSuccess { r ->
                    if (r == null) toast("《${b.title}》人物数据已是最新版本 v${b.version}")
                    else askToApply(b.title, r)
                }.onFailure { e ->
                    if (e is UpdateChecker.Unpublished) toast("《${b.title}》暂未发布在线更新数据")
                    else showFailure(e)
                }
            }
        }.start()
    }

    private fun askToApply(title: String, r: UpdateChecker.Result) {
        val extra = buildString {
            if (r.entry.notes.isNotBlank()) append(r.entry.notes).append("\n\n")
            append("来源：${r.sourceLabel}")
            if (r.entry.bytes > 0) append(" · ${r.entry.bytes / 1024}KB")
            append(" · ${r.elapsedMs}ms")
        }
        AlertDialog.Builder(this)
            .setTitle("《$title》人物数据有新版本 v${r.entry.version}")
            .setMessage(extra)
            .setPositiveButton("更新") { _, _ ->
                runCatching {
                    val current = BookStore.load(this)
                    check(current.id == r.entry.id && current.version < r.entry.version) {
                        "当前书籍或数据版本已变更，请重新检查更新"
                    }
                    BookStore.importText(this, r.text)
                }
                    .onSuccess { b ->
                        toast("已更新到「${b.title}」v${b.version} · ${b.characters.size} 人 · ${b.relations.size} 条关系")
                        refreshData()
                    }
                    .onFailure { toast("更新失败：${it.message}") }
            }
            .setNegativeButton("以后", null)
            .show()
    }

    private fun showFailure(e: Throwable) {
        val msg = when (e) {
            is UpdateChecker.Failure ->
                e.errors.joinToString("\n") { "· ${it.first}：${it.second}" } +
                    "\n\n请稍后重试，也可以从剪贴板导入数据包。"
            else -> e.message ?: e.javaClass.simpleName
        }
        AlertDialog.Builder(this)
            .setTitle("检查更新失败")
            .setMessage(msg)
            .setPositiveButton("好", null)
            .setNeutralButton("设置更新源") { _, _ -> editSource() }
            .show()
    }

    private fun editSource() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            hint = "https://你的对象存储/books  或  http://192.168.1.10:8777"
            setText(UpdateChecker.customBase(this@MainActivity))
            setSingleLine(false)
            setPadding(pad, pad, pad, pad)
        }
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("更新源")
            .setMessage("留空则只用内置的几个源。填了会排在最前面先试。\n\n注意：不要填到头文件（index.json）或数据文件（weicheng-v3.szr.txt），指到放这些文件的目录就行；单独一个文件的地址可以贴在「从剪贴板导入」里。")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                UpdateChecker.setCustomBase(this, input.text.toString())
                refreshData()
            }
            .setNeutralButton("填测试地址") { _, _ ->
                val url = "http://192.168.1.10:8777"
                UpdateChecker.setCustomBase(this, url)
                refreshData()
                toast("已填 $url")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ------------------------------------------------------------ 展示

    private fun refreshData() {
        renderBooks()
        runCatching {
            val b = BookStore.load(this)
            val src = BookStore.sourceLabel(this)
            dataText.text =
                "《${b.title}》v${b.version} · ${b.chapters.size} 章 · " +
                    "${b.characters.size} 人 · ${b.relations.size} 条关系\n" +
                    (
                        listOfNotNull(
                            b.author.takeIf { it.isNotBlank() }?.let { "$it 著" },
                            b.translator.takeIf { it.isNotBlank() }?.let { "$it 译" }
                        ).joinToString(" · ").takeIf { it.isNotBlank() }?.plus("\n") ?: ""
                    ) +
                    "数据来源：$src" +
                    (if (b.updatedAt.isNotBlank()) " · ${b.updatedAt}" else "")
            btnReset.visibility = if (BookStore.isImported(this)) Button.VISIBLE else Button.GONE
            val custom = UpdateChecker.customBase(this)
            val count = UpdateChecker.sources(this).size
            sourceText.text =
                if (custom.isBlank()) "更新源：内置 $count 个（点这里可加镜像地址）"
                else "更新源：$custom（点这里修改）"
        }.onFailure {
            dataText.text = "数据读取失败：${it.message}"
        }
    }

    /** 书库列表：点一下切换当前在读的书，章节进度各存各的 */
    private fun renderBooks() {
        val box = findViewById<LinearLayout>(R.id.bookList)
        box.removeAllViews()
        val cur = runCatching { BookStore.currentId(this) }.getOrDefault(BookStore.DEFAULT_ID)
        val books = runCatching { BookStore.list(this) }.getOrDefault(emptyList())
        val pad = (14 * resources.displayMetrics.density).toInt()
        val gap = (8 * resources.displayMetrics.density).toInt()

        if (books.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "书库里还没有书。"
                setTextColor(0xFF6B6257.toInt())
                textSize = 14f
            })
            return
        }

        for (b in books) {
            val on = b.id == cur
            val row = TextView(this).apply {
                text = buildString {
                    append("《").append(b.title).append("》")
                    if (b.author.isNotBlank()) append(" · ").append(b.author).append(" 著")
                    if (b.translator.isNotBlank()) append(" · ").append(b.translator).append(" 译")
                    if (b.imported) append("  ·  已导入")
                    append("\n")
                    append("${b.chapters} 章 · ${b.characters} 人 · ${b.relations} 条关系")
                }
                setTextColor(if (on) 0xFFF6F1E7.toInt() else 0xFF1F1C18.toInt())
                textSize = 14f
                setLineSpacing(0f, 1.3f)
                setPadding(pad, pad, pad, pad)
                background = if (on) roundRect(0xFF1F1C18.toInt(), null)
                else roundRect(0xFFFDFBF6.toInt(), 0xFFE4DCCD.toInt())
                isClickable = true
                setOnClickListener {
                    if (on) return@setOnClickListener
                    BookStore.setCurrent(this@MainActivity, b.id)
                    toast("已切到《${b.title}》")
                    refreshData()
                }
            }
            box.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            )
        }
    }

    private fun roundRect(fill: Int, stroke: Int?): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = 14 * resources.displayMetrics.density
            setColor(fill)
            if (stroke != null) setStroke(1, stroke)
        }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
