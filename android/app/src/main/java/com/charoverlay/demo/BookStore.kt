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
 * 书库与当前书。
 *
 * 数据来源（后者优先）：
 *   - 内置：assets/books/<id>.json，index.json 里列了顺序
 *   - 导入/下载：应用私有目录 books/<id>.json
 *
 * 「当前在读哪本」存在偏好里，切书只改这个指针，章节进度按书各存各的。
 * 三种进数据的方式仍然收敛到 [importText]：
 *   - 完整数据包：整本替换（会自动切到这本）
 *   - 补丁（只有 characters / relations）：合并到当前这本书上
 * 文本可以带 `SZR1:` 前缀，表示是 zlib+base64 压过的，方便贴来贴去。
 */
object BookStore {

    const val DEFAULT_ID = "weicheng"
    private const val DIR = "books"
    private const val ASSET_DIR = "books"
    private const val INDEX = "index.json"
    private const val MAGIC = "SZR1:"

    private const val PREF = "char_overlay"
    private const val KEY_CURRENT = "current_book"

    /** 书库里一本书的摘要，给主界面列表用 */
    data class Info(
        val id: String,
        val title: String,
        val author: String,
        val translator: String,
        val chapters: Int,
        val characters: Int,
        val relations: Int,
        val version: Int,
        val imported: Boolean
    )

    // ------------------------------------------------------------ 路径 / 存在性

    private fun dir(ctx: Context): File = File(ctx.filesDir, DIR).apply { mkdirs() }

    private fun file(ctx: Context, id: String) = File(dir(ctx), "$id.json")

    fun isImported(ctx: Context, id: String = currentId(ctx)): Boolean = file(ctx, id).exists()

    private fun assetExists(ctx: Context, id: String): Boolean = runCatching {
        ctx.assets.open("$ASSET_DIR/$id.json").close(); true
    }.getOrDefault(false)

    fun exists(ctx: Context, id: String): Boolean =
        isImported(ctx, id) || assetExists(ctx, id)

    fun sourceLabel(ctx: Context, id: String = currentId(ctx)): String =
        if (isImported(ctx, id)) "已导入（本地）" else "内置"

    // ------------------------------------------------------------ 当前书

    fun currentId(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val saved = p.getString(KEY_CURRENT, null)
        if (!saved.isNullOrBlank() && exists(ctx, saved)) return saved
        if (exists(ctx, DEFAULT_ID)) return DEFAULT_ID
        return list(ctx).firstOrNull()?.id ?: DEFAULT_ID
    }

    fun setCurrent(ctx: Context, id: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_CURRENT, id).apply()
    }

    // ------------------------------------------------------------ 书库列表

    /**
     * 按 index.json 的顺序列出内置书，再把目录里多出来的、导入/下载的补在后面。
     * 单本解析失败就跳过，不让一本坏数据拖垮整个列表。
     */
    fun list(ctx: Context): List<Info> {
        val ids = LinkedHashSet<String>()

        // 1) 内置清单（控制顺序）
        runCatching {
            val text = ctx.assets.open("$ASSET_DIR/$INDEX").bufferedReader().use { it.readText() }
            val arr = JSONObject(text).optJSONArray("books") ?: return@runCatching
            for (i in 0 until arr.length()) {
                when (val v = arr.get(i)) {
                    is String -> if (v.isNotBlank()) ids.add(v)
                    is JSONObject -> v.optString("id").takeIf { it.isNotBlank() }?.let(ids::add)
                }
            }
        }

        // 2) assets/books 下所有 *.json
        runCatching {
            ctx.assets.list(ASSET_DIR)?.forEach { n ->
                if (n.endsWith(".json") && n != INDEX) ids.add(n.removeSuffix(".json"))
            }
        }

        // 3) 导入/下载的
        runCatching {
            dir(ctx).listFiles()?.forEach { f ->
                if (f.name.endsWith(".json") && !f.name.endsWith(".tmp")) ids.add(f.name.removeSuffix(".json"))
            }
        }

        return ids.filter { it.isNotBlank() && exists(ctx, it) }.mapNotNull { id ->
            runCatching {
                val b = load(ctx, id)
                Info(
                    id = id,
                    title = b.title.ifBlank { id },
                    author = b.author,
                    translator = b.translator,
                    chapters = b.chapters.size,
                    characters = b.characters.size,
                    relations = b.relations.size,
                    version = b.version,
                    imported = isImported(ctx, id)
                )
            }.getOrNull()
        }
    }

    // ------------------------------------------------------------ 读取 / 缓存

    private fun readText(ctx: Context, id: String): String {
        val f = file(ctx, id)
        if (f.exists()) return f.readText()
        return ctx.assets.open("$ASSET_DIR/$id.json").bufferedReader().use { it.readText() }
    }

    private val cache = HashMap<String, Book>()
    private val stamps = HashMap<String, Long>()

    @Synchronized
    fun load(ctx: Context, id: String = currentId(ctx)): Book {
        val f = file(ctx, id)
        val stamp = if (f.exists()) f.lastModified() else -1L
        cache[id]?.let { if (stamps[id] == stamp) return it }
        val b = Book.parse(readText(ctx, id))
        cache[id] = b
        stamps[id] = stamp
        return b
    }

    private fun invalidate(id: String) {
        cache.remove(id)
        stamps.remove(id)
    }

    // ------------------------------------------------------------ 导入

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
    @Synchronized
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

        if (isFull) {
            // 完整数据包：先校验「书身份」三要素，再决定落到哪个 id
            val probe = Book.parse(body)
            if (probe.title.isBlank()) throw IllegalStateException("数据包缺少书名 title。")
            if (probe.author.isBlank()) throw IllegalStateException("数据包缺少作者 author。")
            val id = resolveId(ctx, probe)
            obj.put("id", id)
            val merged = obj.toString()

            val b = Book.parse(merged)      // 结构校验
            if (b.characters.isEmpty()) throw IllegalStateException("这个包里没有人物")
            if (b.relations.isEmpty()) throw IllegalStateException("这个包里没有关系")

            writeAtomic(ctx, id, merged)
            invalidate(id)
            setCurrent(ctx, id)             // 导入了新书，切过去
            return b
        }

        // 补丁：合并到当前这本书上
        val id = currentId(ctx)
        val cur = JSONObject(readText(ctx, id))
        mergeRelations(cur, obj)
        mergeCharacters(cur, obj)
        cur.put("version", cur.optInt("version", 1) + 1)
        if (obj.has("updatedAt")) cur.put("updatedAt", obj.optString("updatedAt"))
        else cur.put("updatedAt", today())
        val merged = cur.toString()

        val b = Book.parse(merged)          // 结构校验
        if (b.characters.isEmpty()) throw IllegalStateException("这个包里没有人物")
        if (b.relations.isEmpty()) throw IllegalStateException("这个包里没有关系")

        writeAtomic(ctx, id, merged)
        invalidate(id)
        return b
    }

    // ------------------------------------------------------------ 书身份绑定

    /**
     * 一本书由「书名 + 作者 + 译者」三者共同确定。
     * 同一书名换了译者（比如《知更鸟》不同译本）就是两本书——人名、章节都可能不一样。
     * 中文原著没有译者，译者按空串参与比较。
     */
    fun bindKey(title: String, author: String, translator: String): String =
        listOf(title, author, translator)
            .joinToString("|") { it.trim().replace(Regex("\\s+"), "").lowercase() }

    fun bindKey(b: Book): String = bindKey(b.title, b.author, b.translator)

    /**
     * 把一份完整数据包落到某个 id 上：
     *   1) 已有同「书名+作者+译者」的书 → 复用它的 id（当成同一本书更新）
     *   2) 包里的 id 和别的书撞了 → 拒绝，避免覆盖错书
     *   3) 包里没写 id → 按三要素算一个稳定 id
     */
    private fun resolveId(ctx: Context, b: Book): String {
        val key = bindKey(b)

        for (info in list(ctx)) {
            val e = runCatching { load(ctx, info.id) }.getOrNull() ?: continue
            if (bindKey(e) == key) return info.id
        }

        if (b.id.isNotBlank()) {
            val exists2 = runCatching { load(ctx, b.id) }.getOrNull()
            if (exists2 != null && bindKey(exists2) != key) {
                throw IllegalStateException(
                    "id「${b.id}」已经被《${exists2.title}》" +
                        (if (exists2.translator.isNotBlank()) "（${exists2.translator} 译）" else "") +
                        "占用了。\n换一个 id，或者把 id 留空，由 App 按书名/作者/译者自动分配。"
                )
            }
            return b.id
        }

        val base = "b" + Integer.toHexString(key.hashCode()).padStart(8, '0').takeLast(8)
        var id = base
        var n = 2
        while (exists(ctx, id)) {
            val other = runCatching { load(ctx, id) }.getOrNull()
            if (other != null && bindKey(other) == key) return id
            id = "${base}_$n"
            n++
        }
        return id
    }

    private fun writeAtomic(ctx: Context, id: String, text: String) {
        val tmp = File(dir(ctx), "$id.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file(ctx, id))) {
            file(ctx, id).writeText(text)
            tmp.delete()
        }
    }

    /** 删掉导入的版本，回到内置版本（对纯导入的书就是删掉这本） */
    fun reset(ctx: Context, id: String = currentId(ctx)) {
        file(ctx, id).delete()
        invalidate(id)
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
