package com.vaultguard.app.core.media

/** 单张图片的查重指纹（纯数据，便于 JVM 单测） */
data class ImageDigest(
    val id: String,
    val sha256: String = "",
    val perceptualHash: String = ""
)

/** 一组重复/近似重复图片的 ID；exact 表示组内存在 SHA-256 完全相同的图片 */
data class DuplicateGroupIds(
    val ids: List<String>,
    val exact: Boolean,
    val minDistance: Int
)

/**
 * 图库重复检查（纯算法，不依赖 Android）：
 * 1) SHA-256 相同 → 完全相同，直接并组；
 * 2) dHash 汉明距离 ≤ threshold → 近似重复，并组；
 * 3) 连通分量合并后，只返回 ≥2 张的组，按「完全相同优先、组内图片数、距离」排序。
 */
object DuplicateFinder {
    const val DEFAULT_THRESHOLD = 8

    /** 两个 16 位十六进制 dHash 的汉明距离（0~64）；格式不合法返回 65（不视为相似） */
    fun hammingHex(a: String, b: String): Int {
        if (a.length != 16 || b.length != 16) return 65
        val x = runCatching {
            java.lang.Long.parseUnsignedLong(a, 16) xor java.lang.Long.parseUnsignedLong(b, 16)
        }.getOrNull() ?: return 65
        return java.lang.Long.bitCount(x)
    }

    fun group(digests: List<ImageDigest>, threshold: Int = DEFAULT_THRESHOLD): List<DuplicateGroupIds> {
        val n = digests.size
        if (n < 2) return emptyList()
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != c) {
                val next = parent[c]
                parent[c] = r
                c = next
            }
            return r
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }
        val exactPairs = HashSet<Long>()
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val a = digests[i]
                val b = digests[j]
                if (a.sha256.isNotBlank() && a.sha256 == b.sha256) {
                    union(i, j)
                    exactPairs.add((i.toLong() shl 32) or j.toLong())
                } else if (a.perceptualHash.length == 16 && b.perceptualHash.length == 16) {
                    val d = hammingHex(a.perceptualHash, b.perceptualHash)
                    if (d <= threshold) union(i, j)
                }
            }
        }
        val components = LinkedHashMap<Int, MutableList<Int>>()
        for (i in 0 until n) {
            components.getOrPut(find(i)) { mutableListOf() }.add(i)
        }
        return components.values
            .filter { it.size >= 2 }
            .map { indices ->
                var exact = false
                var minDistance = 65
                for (x in indices.indices) {
                    for (y in x + 1 until indices.size) {
                        val i = indices[x]
                        val j = indices[y]
                        val a = digests[i]
                        val b = digests[j]
                        if (a.sha256.isNotBlank() && a.sha256 == b.sha256) exact = true
                        val d = hammingHex(a.perceptualHash, b.perceptualHash)
                        if (d < minDistance) minDistance = d
                    }
                }
                DuplicateGroupIds(indices.map { digests[it].id }, exact, minDistance)
            }
            .sortedWith(compareByDescending<DuplicateGroupIds> { it.exact }.thenByDescending { it.ids.size }.thenBy { it.minDistance })
    }
}
