package com.charoverlay.demo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 联网更新书数据。
 *
 * 只在用户点「检查更新」时发请求；只访问下面这几个地址，别的什么都不发。
 * 多个源并行探测，谁先回谁算数 —— GitHub 在国内常年不通，串行会白等十几秒。
 *
 * 清单格式（放在每个源的根目录，文件名 index.json）：
 * {
 *   "books": [{
 *     "id": "weicheng", "version": 2, "file": "weicheng-v2.szr.txt",
 *     "sha256": "...", "bytes": 8757, "updatedAt": "2026-12-09",
 *     "notes": "补充三闾大学 3 条关系"
 *   }]
 * }
 */
object UpdateChecker {

    // 数据托管仓库：GitHub 的 "用户名/仓库名"（jsDelivr / raw 都基于它拼地址）
    private const val REPO = "huang-hf/reading-companion"

    // TODO 有对象存储之后填这里，例如
    // "https://shuzhongren-data.oss-cn-hangzhou.aliyuncs.com"
    private const val OSS_BASE = ""

    // TODO 有 Gitee 镜像之后填，例如 "https://gitee.com/用户名/仓库名/raw/master/data"
    private const val GITEE_BASE = ""

    private const val PREF = "update"
    private const val KEY_BASE = "custom_base"

    data class Source(val label: String, val base: String)

    data class Entry(
        val id: String,
        val version: Int,
        val file: String,
        val sha256: String,
        val bytes: Long,
        val updatedAt: String,
        val notes: String
    )

    data class Result(
        val sourceLabel: String,
        val entry: Entry,
        val text: String,
        val elapsedMs: Long
    )

    class Failure(val errors: List<Pair<String, String>>) : Exception(
        errors.joinToString("；") { "${it.first} ${it.second}" }
    )

    fun customBase(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_BASE, "") ?: ""

    fun setCustomBase(ctx: Context, base: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_BASE, base.trim()).apply()
    }

    fun sources(ctx: Context): List<Source> {
        val out = ArrayList<Source>()
        val custom = customBase(ctx).trimEnd('/')
        if (custom.isNotEmpty()) out.add(Source("自定义", custom))
        if (OSS_BASE.isNotEmpty()) out.add(Source("对象存储", OSS_BASE.trimEnd('/')))
        if (REPO != "OWNER/REPO") {
            out.add(
                Source(
                    "jsDelivr",
                    "https://cdn.jsdelivr.net/gh/$REPO@main/data"
                )
            )
            out.add(
                Source(
                    "GitHub",
                    "https://raw.githubusercontent.com/$REPO/main/data"
                )
            )
        }
        if (GITEE_BASE.isNotEmpty()) out.add(Source("Gitee", GITEE_BASE.trimEnd('/')))
        return out
    }

    /** 探测清单；有新版就下载并校验。已经是最新返回 null。 */
    fun check(ctx: Context, bookId: String, currentVersion: Int): Result? {
        val srcs = sources(ctx)
        if (srcs.isEmpty()) throw Failure(listOf("配置" to "没有可用的更新源"))

        val started = System.currentTimeMillis()
        val pool = Executors.newFixedThreadPool(srcs.size)
        val ecs = ExecutorCompletionService<Pair<Source, Entry>>(pool)
        val errors = Collections.synchronizedList(ArrayList<Pair<String, String>>())

        for (s in srcs) {
            ecs.submit(Callable {
                try {
                    val body = httpGet("${s.base}/index.json", 6000)
                    Pair(s, parseManifest(String(body, Charsets.UTF_8), bookId))
                } catch (t: Throwable) {
                    errors.add(s.label to (t.message ?: t.javaClass.simpleName))
                    throw t
                }
            })
        }

        var hit: Pair<Source, Entry>? = null
        val deadline = System.currentTimeMillis() + 9000
        while (System.currentTimeMillis() < deadline) {
            if (errors.size == srcs.size) break
            val f = ecs.poll(400, TimeUnit.MILLISECONDS) ?: continue
            val got = runCatching { f.get() }.getOrNull()
            if (got != null) {
                hit = got
                break
            }
        }
        pool.shutdownNow()

        val (src, entry) = hit ?: throw Failure(errors.toList())
        if (entry.version <= currentVersion) return null

        // 先试刚探通的那个源，失败再按顺序试别的
        val order = listOf(src) + srcs.filter { it.base != src.base }
        var lastErr: Pair<String, String>? = null
        for (s in order) {
            try {
                val bytes = httpGet("${s.base}/${entry.file}", 20000)
                val sha = if (entry.sha256.isBlank()) "" else sha256(bytes)
                if (entry.sha256.isNotBlank() && !sha.equals(entry.sha256, ignoreCase = true)) {
                    throw IOException("校验不通过（下载到 ${bytes.size} 字节）")
                }
                return Result(
                    s.label, entry, String(bytes, Charsets.UTF_8),
                    System.currentTimeMillis() - started
                )
            } catch (t: Throwable) {
                lastErr = s.label to (t.message ?: t.javaClass.simpleName)
            }
        }
        throw Failure(listOfNotNull(lastErr))
    }

    // ------------------------------------------------------------ 内部

    /** 直接下载一段数据文本（用户粘贴的是网址时走这里） */
    fun fetchDataText(url: String): String {        val bytes = try {
            httpGet(url, 20000)
        } catch (t: Throwable) {
            throw IllegalStateException("这个地址下载失败：${t.message ?: t.javaClass.simpleName}")
        }
        val text = String(bytes, Charsets.UTF_8)
        if (!text.trimStart().startsWith("{") && !text.trimStart().startsWith("SZR")) {
            throw IllegalStateException("这个地址返回的不是书数据（开头是「${text.take(20).replace("\n", " ")}…」）")
        }
        return text
    }

    private fun parseManifest(text: String, bookId: String): Entry {
        val arr: JSONArray = JSONObject(text).optJSONArray("books")
            ?: throw IllegalStateException("清单格式不对")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") != bookId) continue
            return Entry(
                id = o.getString("id"),
                version = o.getInt("version"),
                file = o.getString("file"),
                sha256 = o.optString("sha256", ""),
                bytes = o.optLong("bytes", 0),
                updatedAt = o.optString("updatedAt", ""),
                notes = o.optString("notes", "")
            )
        }
        throw IllegalStateException("清单里没有这本书（id=$bookId）")
    }

    private fun httpGet(url: String, timeoutMs: Int): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "ShuZhongRen/0.1")
        c.setRequestProperty("Accept", "*/*")
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b)
            .joinToString("") { "%02x".format(it) }
}
