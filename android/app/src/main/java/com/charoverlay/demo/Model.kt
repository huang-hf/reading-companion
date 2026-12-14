package com.charoverlay.demo

import android.content.res.AssetManager
import org.json.JSONObject

data class Chapter(val index: Int, val title: String)

data class Stage(val index: Int, val title: String, val sub: String)

data class Character(
    val id: String,
    val names: List<String>,
    val revealAt: Int,
    val stage: Int,
    val role: String,
    val tag: String,
    val summary: String,
    val byChapter: List<Pair<Int, String>>,
    /** 关系图里用的短名（三字人名去姓，如「方鸿渐」→「鸿渐」）；没有就用全名 */
    val short: String? = null
) {
    val name: String get() = names.firstOrNull() ?: id
}

data class Phase(val at: Int, val label: String, val type: String, val kind: String)

data class Relation(
    val from: String,
    val to: String,
    val phases: List<Phase>,
    val note: String
) {
    /** 这条关系第一次出现（也就是第一次被读者知道）的章节 */
    val revealAt: Int get() = phases.firstOrNull()?.at ?: 1

    /** 读到第 ch 章时，这条关系处于哪一阶段；还没出现返回 null */
    fun at(ch: Int): Phase? = phases.lastOrNull { it.at <= ch }

    fun other(id: String) = if (from == id) to else from
}

class Book(
    val id: String,
    val version: Int,
    val updatedAt: String,
    val title: String,
    val author: String,
    val translator: String,
    val chapters: List<Chapter>,
    val stages: List<Stage>,
    val characters: List<Character>,
    val relations: List<Relation>
) {
    fun char(id: String): Character? = characters.firstOrNull { it.id == id }

    fun chapterTitle(i: Int): String =
        chapters.firstOrNull { it.index == i }?.title ?: "第 $i 章"

    /** 到当前章节为止，这个人的处境说明 */
    fun summaryAt(id: String, ch: Int): String {
        val c = char(id) ?: return ""
        val hit = c.byChapter.filter { it.first <= ch }.maxByOrNull { it.first }
        return hit?.second ?: c.summary
    }

    fun relationsOf(id: String, ch: Int): List<Relation> =
        relations.filter { (it.from == id || it.to == id) && it.at(ch) != null }

    companion object {
        fun loadFromAssets(assets: AssetManager, name: String = "books/weicheng.json"): Book =
            parse(assets.open(name).bufferedReader().use { it.readText() })

        fun parse(text: String): Book {
            val root = JSONObject(text)

            val chapters = ArrayList<Chapter>()
            val ca = root.getJSONArray("chapters")
            for (i in 0 until ca.length()) {
                val o = ca.getJSONObject(i)
                chapters.add(Chapter(o.getInt("index"), o.getString("title")))
            }

            val stages = ArrayList<Stage>()
            val sa = root.optJSONArray("stages")
            if (sa != null) {
                for (i in 0 until sa.length()) {
                    val o = sa.getJSONObject(i)
                    stages.add(
                        Stage(
                            o.getInt("index"),
                            o.optString("title", ""),
                            o.optString("sub", "")
                        )
                    )
                }
            }

            val chars = ArrayList<Character>()
            val cha = root.getJSONArray("characters")
            for (i in 0 until cha.length()) {
                val o = cha.getJSONObject(i)
                val names = ArrayList<String>()
                val na = o.getJSONArray("names")
                for (j in 0 until na.length()) names.add(na.getString(j))
                val by = ArrayList<Pair<Int, String>>()
                val ba = o.optJSONArray("byChapter")
                if (ba != null) {
                    for (j in 0 until ba.length()) {
                        val b = ba.getJSONObject(j)
                        by.add(b.getInt("at") to b.getString("text"))
                    }
                }
                chars.add(
                    Character(
                        id = o.getString("id"),
                        names = names,
                        revealAt = o.optInt("revealAt", 1),
                        stage = o.optInt("stage", o.optInt("revealAt", 1)),
                        role = o.optString("role", ""),
                        tag = o.optString("tag", ""),
                        summary = o.optString("summary", ""),
                        byChapter = by,
                        short = o.optString("short", "").takeIf { it.isNotBlank() }
                    )
                )
            }

            val rels = ArrayList<Relation>()
            val ra = root.getJSONArray("relations")
            for (i in 0 until ra.length()) {
                val o = ra.getJSONObject(i)
                val phases = ArrayList<Phase>()
                val pa = o.optJSONArray("phases")
                if (pa != null) {
                    for (j in 0 until pa.length()) {
                        val p = pa.getJSONObject(j)
                        phases.add(
                            Phase(
                                at = p.optInt("at", 1),
                                label = p.optString("label", ""),
                                type = p.optString("type", ""),
                                kind = p.optString("kind", "neutral")
                            )
                        )
                    }
                } else {
                    // 兼容老写法：一条关系只有一个静态标签
                    phases.add(
                        Phase(
                            at = o.optInt("revealAt", 1),
                            label = o.optString("label", ""),
                            type = o.optString("type", ""),
                            kind = o.optString("kind", "neutral")
                        )
                    )
                }
                phases.sortBy { it.at }
                rels.add(
                    Relation(
                        from = o.getString("from"),
                        to = o.getString("to"),
                        phases = phases,
                        note = o.optString("note", "")
                    )
                )
            }

            return Book(
                id = root.optString("id", ""),
                version = root.optInt("version", 1),
                updatedAt = root.optString("updatedAt", ""),
                title = root.optString("title", ""),
                author = root.optString("author", ""),
                translator = root.optString("translator", ""),
                chapters = chapters,
                stages = stages,
                characters = chars,
                relations = rels
            )
        }
    }
}
