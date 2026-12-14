package com.charoverlay.demo

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 联网更新书数据。
 *
 * 只在用户点「检查更新」时发请求；只访问下面这几个地址，别的什么都不发。
 * 并行比较清单，优先从 jsDelivr 下载，慢时让备用源同时尝试。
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

    private const val MANIFEST_MS = 6000
    private const val BACKUP_DELAY_MS = 1200L
    private const val DOWNLOAD_MS = 12000
    private val digestPattern = Regex("[0-9a-fA-F]{64}")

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
    class Unpublished : Exception("线上清单暂未收录这本书")

    fun customBase(ctx: Context): String =
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_BASE, "") ?: ""

    fun setCustomBase(ctx: Context, base: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_BASE, base.trim()).apply()
    }

    internal val builtIns = listOf(
        Source("jsDelivr", "https://cdn.jsdelivr.net/gh/$REPO@main/data"),
        Source("GitHub Raw", "https://raw.githubusercontent.com/$REPO/main/data")
    )

    fun sources(ctx: Context): List<Source> = buildList {
        val custom = customBase(ctx).trimEnd('/')
        if (custom.isNotEmpty()) add(Source("自定义", custom))
        addAll(builtIns)
    }.distinctBy { it.base }

    /** 探测清单；有新版就下载并校验。已经是最新返回 null。 */
    fun check(ctx: Context, bookId: String, currentVersion: Int): Result? =
        check(sources(ctx), bookId, currentVersion)

    internal fun check(
        srcs: List<Source>, bookId: String, currentVersion: Int,
        get: (String, Int) -> ByteArray = ::httpGet
    ): Result? {
        if (srcs.isEmpty()) throw Failure(listOf("配置" to "没有可用的更新源"))

        val started = nowMs()
        val manifests = collect(srcs, MANIFEST_MS) { source ->
            val body = get("${source.base}/index.json", MANIFEST_MS)
            parseManifest(body.toString(Charsets.UTF_8), bookId)
        }
        // 按配置顺序打破同版本平局，避免最快的旧缓存决定版本。
        val entry = srcs.mapNotNull { manifests[it] }.maxByOrNull { it.version }
            ?: throw Unpublished()
        if (entry.version <= currentVersion) return null

        val downloads = collect(srcs, DOWNLOAD_MS, BACKUP_DELAY_MS) { source ->
            val bytes = get("${source.base}/${entry.file}", DOWNLOAD_MS)
            if ((entry.bytes > 0 && bytes.size.toLong() != entry.bytes) ||
                !sha256(bytes).equals(entry.sha256, ignoreCase = true)) {
                throw IOException("数据包校验失败")
            }
            Result(source.label, entry, bytes.toString(Charsets.UTF_8), nowMs() - started)
        }
        return downloads.values.first()
    }

    private fun nowMs() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    /** 清单并发收集。下载延迟启动备用源，任意一份校验成功就返回。 */
    private fun <T> collect(
        sources: List<Source>, timeoutMs: Int, backupDelay: Long = 0,
        fetch: (Source) -> T
    ): Map<Source, T> {
        val pool = Executors.newFixedThreadPool(sources.size)
        val queue = ExecutorCompletionService<Pair<Source, kotlin.Result<T>>>(pool)
        val results = mutableMapOf<Source, T>()
        val errors = mutableListOf<Pair<String, String>>()
        val pending = sources.toMutableSet()
        var deadline = nowMs() + timeoutMs
        var next = 0
        fun launch() {
            val source = sources[next++]
            queue.submit(Callable { source to runCatching { fetch(source) } })
        }
        try {
            if (backupDelay == 0L) repeat(sources.size) { launch() } else launch()
            while (pending.isNotEmpty()) {
                val remaining = deadline - nowMs()
                if (remaining <= 0) break
                val wait = if (next < sources.size) minOf(backupDelay, remaining) else remaining
                val done = queue.poll(wait, TimeUnit.MILLISECONDS)
                if (done != null) {
                    val (source, outcome) = done.get()
                    pending.remove(source)
                    outcome.onSuccess { value ->
                        results[source] = value
                        if (backupDelay > 0) return results
                        // 首份有效记录后留两秒给另一个源。缺书时仍等完整窗口。
                        if (value != null) deadline = minOf(deadline, nowMs() + 2000)
                    }.onFailure { errors += source.label to (it.message ?: "请求失败") }
                }
                if (next < sources.size && nowMs() < deadline) launch()
            }
            pending.forEach { errors += it.label to "请求超时" }
            if (results.values.none { it != null } && errors.isNotEmpty()) {
                results.keys.forEach { errors += it.label to "清单暂未收录这本书" }
                throw Failure(errors)
            }
            return results
        } finally {
            pool.shutdownNow()
        }
    }

    // ------------------------------------------------------------ 内部

    /** 直接下载一段数据文本（用户粘贴的是网址时走这里） */
    fun fetchDataText(url: String): String {
        val bytes = try {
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

    private fun parseManifest(text: String, bookId: String): Entry? {
        val arr = JSONObject(text).optJSONArray("books")
            ?: throw IllegalStateException("清单格式不对")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") != bookId) continue
            return Entry(
                id = o.getString("id"),
                version = o.getInt("version"),
                file = o.getString("file"),
                sha256 = o.optString("sha256", "").also {
                    require(digestPattern.matches(it)) { "清单缺少有效的 SHA-256 校验值" }
                },
                bytes = o.optLong("bytes", 0),
                updatedAt = o.optString("updatedAt", ""),
                notes = o.optString("notes", "")
            )
        }
        return null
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
