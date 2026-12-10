package com.charoverlay.demo

/**
 * 人名匹配：最长优先 + 不重叠。
 * 先收集所有候选命中，按长度降序贪心占位，最后按位置排序。
 * 例："方鸿渐" 与 "鸿渐" 都命中同一处时，只保留更长的那个。
 */
object Matcher {

    data class Hit(val id: String, val start: Int, val end: Int) {
        val len: Int get() = end - start
    }

    fun find(text: String, dict: List<Pair<String, List<String>>>): List<Hit> {
        if (text.isEmpty()) return emptyList()
        val cands = ArrayList<Hit>()
        for ((id, names) in dict) {
            for (n in names) {
                if (n.isEmpty()) continue
                var i = text.indexOf(n)
                while (i >= 0) {
                    cands.add(Hit(id, i, i + n.length))
                    i = text.indexOf(n, i + 1)
                }
            }
        }
        cands.sortWith(compareByDescending<Hit> { it.len }.thenBy { it.start })

        val taken = ArrayList<Hit>()
        for (c in cands) {
            var ok = true
            for (t in taken) {
                if (c.start < t.end && c.end > t.start) {
                    ok = false
                    break
                }
            }
            if (ok) taken.add(c)
        }
        taken.sortBy { it.start }
        return taken
    }
}
