package com.charoverlay.demo

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简的本地事件记录，用来回答「无障碍为什么又掉了」。
 *
 * 只记时间点和事件，不记任何内容。存在应用私有目录，最多留 [MAX] 行。
 * 主界面「自检」里能看到最近几条，也能一键复制发出来。
 */
object Diag {

    private const val FILE = "diag.log"
    private const val MAX = 80

    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun log(ctx: Context, event: String) {
        val line = "${fmt.format(Date())}  $event"
        runCatching {
            val f = file(ctx)
            val lines = if (f.exists()) f.readLines().toMutableList() else ArrayList()
            lines.add(line)
            while (lines.size > MAX) lines.removeAt(0)
            f.writeText(lines.joinToString("\n"))
        }
    }

    /** 最近 n 条，新的在后 */
    fun tail(ctx: Context, n: Int = 12): List<String> = runCatching {
        val f = file(ctx)
        if (!f.exists()) emptyList() else f.readLines().takeLast(n)
    }.getOrDefault(emptyList())

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }
}
