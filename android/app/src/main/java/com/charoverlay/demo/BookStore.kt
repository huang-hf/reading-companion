package com.charoverlay.demo

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Inflater

/**
 * 书数据存放与更新。
 *
 * 出厂数据在 assets 里；用户导入的数据放在应用私有目录，优先于内置版本。
 * 三种进来的方式：剪贴板文本、文件、以后可能的联网更新 —— 都收敛到 [importText]：
 *   - 完整数据包：整本替换
 *   - 补丁（只有 characters / relations）：合并到当前数据上
 * 文本可以带 `SZR1:` 前缀，表示是 zlib+base64 压过的，方便贴来贴去。
 */
object BookStore {

    const val BOOK_ID = "weicheng"
    private const val DIR = "books"
    private const val MAGIC = "SZR1:"

    private fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    private fun file(ctx: Context, id: String = BOOK_ID) = File(dir(ctx), "$id.json")

    fun isImported(ctx: Context, id: String = BOOK_ID): Boolean = file(ctx, id).exists()

    /** 当前生效的数据来源描述 */
    fun sourceLabel(ctx: Context, id: String = BOOK_ID): String =
        if (isImported(ctx, id)) "已导入（本地）" else "内置"

    private fun readText(ctx: Context, id: String = BOOK_ID): String {
        val f = file(ctx, id)
        if (f.exists()) return f.readText()
        return ctx.assets.open("$id.json").bufferedReader().use { it.readText() }
    }

    // 用户导入后，无障碍服务不重启也要读到新数据
    @Volatile private var cachedMtime = Long.MIN_VALUE
    @Volatile private var cached: Book? = null

    fun load(ctx: Context, id: String = BOOK_ID): Book {
        val f = file(ctx, id)
        val mtime = if (f.exists()) f.lastModified() else -1L
        val c = cached
        if (c != null && mtime == cachedMtime) return c
        val b = Book.parse(readText(ctx, id))
        cached = b
        cachedMtime = mtime
        return b
    }

    fun import(ctx: Context, uri: Uri): Book {
        val text = ctx.contentResolver.openInputStream(uri)?.use {
            it.bufferedReader().readText()
        } ?: throw IllegalStateException("读不到这个文件")
        return importText(ctx, text)
    }

    /**
     * 吃一段文本：完整数据包 or 补丁 or 一个下载地址。
     * 解析通过才落盘，避免把能用的数据写坏。
     */
    fun importText(ctx: Context, text: String): Book {
        val raw = text.trim()
        if (raw.isEmpty()) throw IllegalStateException("剪贴板是空的")

        val body = if (raw.startsWith("http://") || raw.startsWith("https://")) {
            UpdateChecker.fetchDataText(raw)
        } else {
            decode(raw)
        }
        if (body.isBlank()) throw IllegalStateException("内容是空的")

        val obj = try {
            JSONObject(body)
        } catch (e: Exception) {
            // 大部分是「粘贴了一段普通文字」，不要把 org.json 的异常丢给用户
            val head = body.take(20).replace("\n", " ")
            throw IllegalStateException(
                "这段内容不是书数据，看起来是一段普通文字（「$head…」）。\n" +
                    "要导入数据，请复制以 { 开头的 JSON、或 SZR1: 开头的文本、" +
                    "或一个数据地址。"
            )
        }
        val isFull = obj.has("chapters") && obj.has("characters")
        if (!isFull && !obj.has("relations") && !obj.has("characters")) {
            throw IllegalStateException(
                "这段 JSON 里既没有 characters 也没有 relations，" +
                    "不是书数据，也不是补丁。"
            )
        }

        val merged: String
        if (isFull) {
            merged = obj.toString()
        } else {
            // 补丁：在当前生效的数据上合并
            val cur = JSONObject(readText(ctx))
            mergeRelations(cur, obj)
            mergeCharacters(cur, obj)
            cur.put("version", cur.optInt("version", 1) + 1)
            if (obj.has("updatedAt")) cur.put("updatedAt", obj.optString("updatedAt"))
            else cur.put("updatedAt", today())
            merged = cur.toString()
        }

        val b = Book.parse(merged)      // 结构校验
        if (b.characters.isEmpty()) throw IllegalStateException("这个包里没有人物")
        if (b.relations.isEmpty()) throw IllegalStateException("这个包里没有关系")
        val id = b.id.ifBlank { BOOK_ID }
        if (id != BOOK_ID) throw IllegalStateException("这不是《围城》的数据包（包内 id=$id）")

        val tmp = File(dir(ctx), "$id.json.tmp")
        tmp.writeText(merged)
        if (!tmp.renameTo(file(ctx, id))) {
            file(ctx, id).writeText(merged)
            tmp.delete()
        }
        cached = null
        cachedMtime = Long.MIN_VALUE
        return b
    }

    /** 删掉导入的版本，回到内置版本 */
    fun reset(ctx: Context, id: String = BOOK_ID) {
        file(ctx, id).delete()
        cached = null
        cachedMtime = Long.MIN_VALUE
    }

    // ------------------------------------------------------------ 内部

    private fun today(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun decode(text: String): String {
        if (!text.startsWith(MAGIC)) return text
        val raw = Base64.decode(text.removePrefix(MAGIC).replace("\n", "").replace("\r", ""), Base64.DEFAULT)
        val inflater = Inflater()
        inflater.setInput(raw)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var guard = 0
        while (!inflater.finished() && guard < 1000) {
            guard++
            val n = runCatching { inflater.inflate(buf) }.getOrElse { -1 }
            if (n < 0) break
            if (n == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                out.write(buf, 0, n)
            }
        }
        inflater.end()
        return out.toString("UTF-8")
    }

    private fun pairKey(o: JSONObject) =
        listOf(o.getString("from"), o.getString("to")).sorted().joinToString("|")

    private fun mergeRelations(cur: JSONObject, patch: JSONObject) {
        val pa = patch.optJSONArray("relations") ?: return
        val ca = cur.optJSONArray("relations") ?: return
        val byKey = LinkedHashMap<String, JSONObject>()
        for (i in 0 until ca.length()) {
            val o = ca.getJSONObject(i)
            byKey[pairKey(o)] = o
        }
        for (i in 0 until pa.length()) {
            val o = pa.getJSONObject(i)
            byKey[pairKey(o)] = o
        }
        val arr = org.json.JSONArray()
        for (v in byKey.values) arr.put(v)
        cur.put("relations", arr)
    }

    private fun mergeCharacters(cur: JSONObject, patch: JSONObject) {
        val pa = patch.optJSONArray("characters") ?: return
        val ca = cur.optJSONArray("characters") ?: return
        val byId = LinkedHashMap<String, JSONObject>()
        for (i in 0 until ca.length()) {
            val o = ca.getJSONObject(i)
            byId[o.getString("id")] = o
        }
        for (i in 0 until pa.length()) {
            val o = pa.getJSONObject(i)
            byId[o.getString("id")] = o
        }
        val arr = org.json.JSONArray()
        for (v in byId.values) arr.put(v)
        cur.put("characters", arr)
    }
}
