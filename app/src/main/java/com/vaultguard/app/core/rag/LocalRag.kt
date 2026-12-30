package com.vaultguard.app.core.rag

import com.vaultguard.app.core.note.NoteFulltext
import java.util.Locale
import kotlin.math.ln

/** 一条检索命中：doc 为命中的资料片段，score 为混合相关度（0~1），snippet 为围绕命中词的摘录 */
data class RagHit(
    val doc: KnowledgeDoc,
    val score: Double,
    val snippet: String,
    val matchedTokens: List<String> = emptyList()
)

/** 预构建的本地 RAG 索引（不可变；一次查询内可复用） */
class RagIndex internal constructor(
    val docs: List<KnowledgeDoc>,
    internal val docTokens: List<Map<String, Int>>,
    internal val docLengths: IntArray,
    internal val avgLength: Double,
    internal val titleTokens: List<Set<String>>,
    internal val tagTokens: List<Set<String>>,
    internal val allPostings: Map<String, List<Int>>,
    internal val charBigrams: List<Set<String>>
)

/**
 * 本地 RAG 混合检索 R1（纯 Kotlin，无 Android 依赖、不联网、不调用模型）：
 *
 * 三路信号融合（回忆型提问通常很短，关键词 + 字面两条通道互补）：
 * 1. **词元 BM25**：复用笔记域分词口径（中文单字 + 相邻双字、英文/数字小写单词），
 *    对正文做 tf 饱和 + 文档长度归一的 BM25；查询含双字/单词时只用它们匹配（与 [NoteFulltext] 一致），
 *    避免单字带来过多误召回；标题命中的词元再加权（TITLE_BOOST），标签命中的词元轻加权（TAG_BOOST）；
 * 2. **字符 bigram 相似度**：去掉空白与标点后取相邻字符对，用 Dice 系数衡量字面重叠
 *    （对错别字、词序变化、跨词边界更宽容；Dice ≥ [NGRAM_MIN] 的文档即使 BM25 未命中也会进入候选）；
 * 3. **查询覆盖度**：命中的有效查询词元权重占全部有效查询词元的比例，避免只命中一个泛词就排前面。
 *
 * 最终分数 = 0.65 × 归一化 BM25 + 0.25 × 字符 Dice + 0.10 × 覆盖度；
 * 排序：分数降序 → updatedAt 降序 → doc.id 升序；同一 refId 最多保留 [MAX_CHUNKS_PER_REF] 个片段。
 */
object LocalRag {
    const val MAX_QUERY = 80
    const val MAX_INDEX_CHARS = 2_000
    const val DEFAULT_LIMIT = 5
    const val MAX_LIMIT = 10
    const val MAX_CHUNKS_PER_REF = 2
    const val SNIPPET_CHARS = 100
    const val NGRAM_MIN = 0.30

    private const val K1 = 1.2
    private const val B = 0.75
    /** 标题命中视为正文命中的 2 倍权重（用户常按标题回忆）；标签命中轻加权 */
    private const val TITLE_BOOST = 2.0
    private const val TAG_BOOST = 0.6
    private const val W_BM25 = 0.65
    private const val W_NGRAM = 0.25
    private const val W_COVERAGE = 0.10

    /** 分词计数（小写；中文：单字与相邻双字各计一次；英文/数字：连续串作为一个词，单字符也算） */
    internal fun tokenizeWithFreq(text: String): LinkedHashMap<String, Int> {
        val capped = if (text.length > MAX_INDEX_CHARS) text.substring(0, MAX_INDEX_CHARS) else text
        val lower = capped.lowercase(Locale.ROOT)
        val out = LinkedHashMap<String, Int>()
        val cjk = StringBuilder()
        val word = StringBuilder()

        fun put(token: String) {
            if (token.isEmpty()) return
            out[token] = (out[token] ?: 0) + 1
        }

        fun flushCjk() {
            if (cjk.isEmpty()) return
            for (i in cjk.indices) {
                put(cjk[i].toString())
                if (i + 1 < cjk.length) put("${cjk[i]}${cjk[i + 1]}")
            }
            cjk.setLength(0)
        }

        fun flushWord() {
            if (word.isEmpty()) return
            put(word.toString())
            word.setLength(0)
        }

        for (ch in lower) {
            when {
                isCjk(ch) -> {
                    flushWord()
                    cjk.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    word.append(ch)
                }
                else -> {
                    flushCjk()
                    flushWord()
                }
            }
        }
        flushCjk()
        flushWord()
        return out
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    /** 词元权重：单字符 1，双字/多字符（中文 bigram、英文单词）2 */
    private fun tokenWeight(token: String): Double = if (token.length >= 2) 2.0 else 1.0

    /** 去空白与标点后的相邻字符对（小写）；用于字面相似度通道 */
    internal fun charBigrams(text: String): Set<String> {
        val capped = if (text.length > MAX_INDEX_CHARS) text.substring(0, MAX_INDEX_CHARS) else text
        val clean = StringBuilder(capped.length)
        for (ch in capped.lowercase(Locale.ROOT)) {
            if (ch.isLetterOrDigit()) clean.append(ch)
        }
        if (clean.length < 2) return emptySet()
        val out = HashSet<String>(clean.length)
        for (i in 0 until clean.length - 1) out.add(clean.substring(i, i + 2))
        return out
    }

    fun build(docs: List<KnowledgeDoc>): RagIndex {
        val docTokens = ArrayList<Map<String, Int>>(docs.size)
        val lengths = IntArray(docs.size)
        val titleTokens = ArrayList<Set<String>>(docs.size)
        val tagTokens = ArrayList<Set<String>>(docs.size)
        val postings = HashMap<String, MutableList<Int>>()
        val bigrams = ArrayList<Set<String>>(docs.size)

        fun index(idx: Int, token: String) {
            val list = postings[token]
            if (list == null) postings[token] = mutableListOf(idx) else if (list.lastOrNull() != idx) list.add(idx)
        }

        for ((idx, doc) in docs.withIndex()) {
            val bodyTokens = tokenizeWithFreq(doc.text)
            docTokens.add(bodyTokens)
            lengths[idx] = bodyTokens.values.sum().coerceAtMost(MAX_INDEX_CHARS)
            val title = tokenizeWithFreq(doc.title).keys
            val tags = doc.tags.flatMap { tokenizeWithFreq(it).keys }.toSet()
            titleTokens.add(title)
            tagTokens.add(tags)
            bodyTokens.keys.forEach { index(idx, it) }
            title.forEach { index(idx, it) }
            tags.forEach { index(idx, it) }
            bigrams.add(charBigrams(buildString {
                append(doc.title)
                if (doc.tags.isNotEmpty()) append(' ').append(doc.tags.joinToString(" "))
                if (doc.text.isNotEmpty()) append(' ').append(doc.text)
            }))
        }
        val avg = if (docs.isEmpty()) 0.0 else lengths.sum().toDouble() / docs.size
        return RagIndex(
            docs = docs,
            docTokens = docTokens,
            docLengths = lengths,
            avgLength = avg,
            titleTokens = titleTokens,
            tagTokens = tagTokens,
            allPostings = postings.mapValues { it.value.toList() },
            charBigrams = bigrams
        )
    }

    private class Scored(val idx: Int, var bm25: Double, var ngram: Double, var coverage: Double, val matched: MutableList<String>)

    fun search(index: RagIndex, query: String, limit: Int = DEFAULT_LIMIT): List<RagHit> {
        val cleanQuery = query.trim().take(MAX_QUERY)
        val safeLimit = limit.coerceIn(1, MAX_LIMIT)
        if (cleanQuery.isEmpty() || index.docs.isEmpty()) return emptyList()
        val qTokens = tokenizeWithFreq(cleanQuery)
        if (qTokens.isEmpty()) return emptyList()
        // 查询包含双字/单词词元时只用它们匹配，单字退回仅在查询本身只有一个字（或全是单字）时使用
        val effective = if (qTokens.keys.any { it.length >= 2 }) {
            qTokens.filterKeys { it.length >= 2 }
        } else {
            qTokens
        }
        if (effective.isEmpty()) return emptyList()
        val totalQueryWeight = effective.entries.sumOf { tokenWeight(it.key) * countWeight(it.value) }
        val docCount = index.docs.size
        val scored = HashMap<Int, Scored>()

        for ((token, freq) in effective) {
            val posting = index.allPostings[token] ?: continue
            val df = posting.size
            val idf = ln(1.0 + (docCount - df + 0.5) / (df + 0.5))
            val weight = tokenWeight(token) * countWeight(freq)
            for (idx in posting) {
                val tf = index.docTokens[idx][token] ?: 0
                var part = 0.0
                if (tf > 0 && index.avgLength > 0.0) {
                    val lenNorm = 1.0 - B + B * (index.docLengths[idx] / index.avgLength)
                    part += idf * weight * (tf * (K1 + 1.0)) / (tf + K1 * lenNorm)
                }
                if (token in index.titleTokens[idx]) part += idf * weight * TITLE_BOOST
                if (token in index.tagTokens[idx]) part += idf * weight * TAG_BOOST
                if (part <= 0.0) continue
                val entry = scored.getOrPut(idx) { Scored(idx, 0.0, 0.0, 0.0, mutableListOf()) }
                entry.bm25 += part
                entry.matched.add(token)
            }
        }
        val maxBm25 = scored.values.maxOfOrNull { it.bm25 } ?: 0.0

        val queryGrams = charBigrams(cleanQuery)
        if (queryGrams.isNotEmpty()) {
            for (idx in index.docs.indices) {
                val docGrams = index.charBigrams[idx]
                if (docGrams.isEmpty()) continue
                var inter = 0
                for (gram in queryGrams) if (gram in docGrams) inter++
                if (inter == 0) continue
                val dice = 2.0 * inter / (queryGrams.size + docGrams.size)
                val existing = scored[idx]
                if (existing != null) {
                    existing.ngram = dice
                } else if (dice >= NGRAM_MIN) {
                    scored[idx] = Scored(idx, 0.0, dice, 0.0, mutableListOf())
                }
            }
        }
        if (scored.isEmpty()) return emptyList()

        for (entry in scored.values) {
            entry.coverage = if (totalQueryWeight <= 0.0) 0.0 else {
                entry.matched.sumOf { tokenWeight(it) * countWeight(effective[it] ?: 1) }.coerceAtMost(totalQueryWeight) / totalQueryWeight
            }
        }
        val ranked = scored.values
            .map { entry ->
                val bm25Norm = if (maxBm25 > 0.0) entry.bm25 / maxBm25 else 0.0
                entry to (W_BM25 * bm25Norm + W_NGRAM * entry.ngram + W_COVERAGE * entry.coverage)
            }
            .sortedWith(
                compareByDescending<Pair<Scored, Double>> { it.second }
                    .thenByDescending { index.docs[it.first.idx].updatedAt }
                    .thenBy { index.docs[it.first.idx].id }
            )

        val out = ArrayList<RagHit>(safeLimit)
        val perRef = HashMap<String, Int>()
        for ((entry, score) in ranked) {
            if (out.size >= safeLimit) break
            val doc = index.docs[entry.idx]
            val used = perRef[doc.refId] ?: 0
            if (used >= MAX_CHUNKS_PER_REF) continue
            perRef[doc.refId] = used + 1
            out.add(
                RagHit(
                    doc = doc,
                    score = score,
                    snippet = if (doc.text.isEmpty()) "" else NoteFulltext.snippet(doc.text, cleanQuery, SNIPPET_CHARS),
                    matchedTokens = entry.matched.distinct().sortedByDescending { tokenWeight(it) }.take(8)
                )
            )
        }
        return out
    }

    /** 同一查询词元在查询里重复出现时最多按 2 次计权，避免叠词把分数放大 */
    private fun countWeight(freq: Int): Double = minOf(freq, 2).toDouble()
}
