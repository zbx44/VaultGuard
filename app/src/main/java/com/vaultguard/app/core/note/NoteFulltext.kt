package com.vaultguard.app.core.note

import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteFulltextIndex
import java.util.Locale

/**
 * 笔记全文检索（纯 Kotlin，无 Android 依赖，可在 JVM 单测中验证）：
 * - 中文按「单字 + 相邻双字」切词（bigram 权重 2，单字权重 1），英文/数字按单词切（全小写）；
 * - 倒排索引 postings 为 词元 → 笔记 ID，tokensByNote 用于增量删除 / 更新；
 * - 检索为 OR + 加权打分：命中词元权重之和越高越靠前，同分由调用方按更新时间排序；
 * - 只索引前 [MAX_INDEX_CHARS] 个字符，避免超长笔记把索引撑大；标题与标签一并入索引；
 * - v1.16 起 AI 摘要与自动标签同样进入索引，生成 / 清空摘要后增量更新该条笔记的词元。
 */
object NoteFulltext {
    const val INDEX_VERSION = NoteFulltextIndex.NOTE_FULLTEXT_VERSION
    const val MAX_TITLE = 80
    const val MAX_CONTENT = 10_000
    const val MAX_QUERY = 60
    const val MAX_TAG = 20
    const val MAX_TAGS = 20
    const val MAX_INDEX_CHARS = 4_000
    const val SNIPPET_CHARS = 90
    const val UNTITLED = "未命名笔记"

    data class Hit(val noteId: String, val score: Int, val matchedTokens: List<String>)

    /** 词元化：返回 词元 → 权重（同一词元取最大权重） */
    fun weightedTokens(text: String): Map<String, Int> {
        if (text.isEmpty()) return emptyMap()
        val capped = if (text.length > MAX_INDEX_CHARS) text.substring(0, MAX_INDEX_CHARS) else text
        val lower = capped.lowercase(Locale.ROOT)
        val out = LinkedHashMap<String, Int>()
        val cjk = StringBuilder()
        val word = StringBuilder()

        fun put(token: String, weight: Int) {
            if (token.isEmpty()) return
            val prev = out[token] ?: 0
            if (weight > prev) out[token] = weight
        }

        fun flushCjk() {
            if (cjk.isEmpty()) return
            for (i in cjk.indices) {
                put(cjk[i].toString(), 1)
                if (i + 1 < cjk.length) put("${cjk[i]}${cjk[i + 1]}", 2)
            }
            cjk.setLength(0)
        }

        fun flushWord() {
            if (word.isEmpty()) return
            put(word.toString(), if (word.length >= 2) 2 else 1)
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

    /** 词元列表（按出现顺序，不重复） */
    fun tokens(text: String): List<String> = weightedTokens(text).keys.toList()

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    private fun indexText(note: Note): String = buildString {
        append(note.title)
        append('\n')
        if (note.tags.isNotEmpty()) {
            append(note.tags.joinToString(" "))
            append('\n')
        }
        // v1.16：AI 摘要与自动标签同样可搜（生成 / 清空摘要后会走 upsert 增量更新）
        if (note.aiTags.isNotEmpty()) {
            append(note.aiTags.joinToString(" "))
            append('\n')
        }
        if (note.aiSummary.isNotBlank()) {
            append(note.aiSummary)
            append('\n')
        }
        append(note.content)
    }

    /** 由一组笔记全量重建索引（回收站笔记不入索引） */
    fun build(notes: List<Note>, now: Long = System.currentTimeMillis()): NoteFulltextIndex {
        var index = NoteFulltextIndex(version = INDEX_VERSION, updatedAt = now)
        for (note in notes) {
            if (note.isTrashed) continue
            index = upsert(index, note, now)
        }
        return index
    }

    /** 新增或更新一条笔记的倒排记录；笔记在回收站时等价于移除 */
    fun upsert(index: NoteFulltextIndex, note: Note, now: Long = System.currentTimeMillis()): NoteFulltextIndex {
        val cleaned = removeTokens(index, note.id)
        if (note.isTrashed) return cleaned.copy(version = INDEX_VERSION, updatedAt = now)
        val tokens = weightedTokens(indexText(note))
        val postings = cleaned.postings.toMutableMap()
        val tokenList = tokens.keys.toList()
        for (token in tokenList) {
            val ids = postings[token].orEmpty()
            if (note.id !in ids) postings[token] = ids + note.id
        }
        return NoteFulltextIndex(
            version = INDEX_VERSION,
            updatedAt = now,
            postings = postings,
            tokensByNote = cleaned.tokensByNote + (note.id to tokenList)
        )
    }

    /** 删除一条笔记的全部倒排记录 */
    fun remove(index: NoteFulltextIndex, noteId: String, now: Long = System.currentTimeMillis()): NoteFulltextIndex =
        removeTokens(index, noteId).copy(version = INDEX_VERSION, updatedAt = now)

    private fun removeTokens(index: NoteFulltextIndex, noteId: String): NoteFulltextIndex {
        val recorded = index.tokensByNote.containsKey(noteId)
        val oldTokens = index.tokensByNote[noteId].orEmpty()
        if (!recorded && oldTokens.isEmpty()) return index
        val postings = index.postings.toMutableMap()
        for (token in oldTokens) {
            val ids = postings[token] ?: continue
            val remaining = ids.filterNot { it == noteId }
            if (remaining.isEmpty()) postings.remove(token) else postings[token] = remaining
        }
        if (!recorded) {
            // 防御：tokensByNote 缺失时兜底扫描，清除残留的 noteId
            for ((token, ids) in postings.entries.toList()) {
                if (noteId !in ids) continue
                val remaining = ids.filterNot { it == noteId }
                if (remaining.isEmpty()) postings.remove(token) else postings[token] = remaining
            }
        }
        return index.copy(postings = postings, tokensByNote = index.tokensByNote - noteId)
    }

    /** 全文检索：OR 语义 + 词元权重打分；结果按分数降序、同分按 noteId 升序 */
    fun search(index: NoteFulltextIndex, query: String): List<Hit> {
        val queryTokens = weightedTokens(query)
        if (queryTokens.isEmpty()) return emptyList()
        // 查询包含双字/单词时只用权重 2 的词元匹配，避免单字（如「周」命中「周末」）带来越来越多的误召回；
        // 仅当查询本身只有一个字（没有双字/单词词元）时才退回单字匹配
        val effective = if (queryTokens.values.any { it >= 2 }) {
            queryTokens.filterValues { it >= 2 }
        } else {
            queryTokens
        }
        val scores = HashMap<String, Int>()
        val matched = HashMap<String, MutableList<String>>()
        for ((token, weight) in effective) {
            val ids = index.postings[token] ?: continue
            for (id in ids) {
                scores[id] = (scores[id] ?: 0) + weight
                matched.getOrPut(id) { mutableListOf() }.add(token)
            }
        }
        return scores.map { (id, score) -> Hit(id, score, matched[id].orEmpty().sorted()) }
            .sortedWith(compareByDescending<Hit> { it.score }.thenBy { it.noteId })
    }

    /** 命中片段：围绕首个命中词截取窗口，压缩换行为空格；未命中时返回正文开头 */
    fun snippet(content: String, query: String?, maxLen: Int = SNIPPET_CHARS): String {
        val clean = content.replace(WHITESPACE, " ").trim()
        if (clean.isEmpty() || maxLen <= 0) return ""
        val needle = query?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (needle.isNotEmpty()) {
            val candidates = buildList {
                add(needle.replace(WHITESPACE, " "))
                addAll(weightedTokens(needle).keys.sortedByDescending { it.length }.take(8))
            }
            val lower = clean.lowercase(Locale.ROOT)
            var pos = -1
            for (candidate in candidates) {
                if (candidate.isEmpty()) continue
                val at = lower.indexOf(candidate)
                if (at >= 0 && (pos < 0 || at < pos)) pos = at
            }
            if (pos >= 0) {
                val start = (pos - maxLen / 3).coerceIn(0, (clean.length - maxLen).coerceAtLeast(0))
                val end = (start + maxLen).coerceAtMost(clean.length)
                val prefix = if (start > 0) "…" else ""
                val suffix = if (end < clean.length) "…" else ""
                return prefix + clean.substring(start, end).trim() + suffix
            }
        }
        return if (clean.length <= maxLen) clean else clean.take(maxLen) + "…"
    }

    /** 从正文第一行推导标题（最多 20 字）；正文为空返回空串 */
    fun deriveTitle(content: String): String {
        val first = content.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        val clean = first.replace(WHITESPACE, " ")
        return if (clean.length <= 20) clean else clean.take(20)
    }

    /** 规范化标题：优先用户标题；为空时从正文首行推导，仍为空用「未命名笔记」 */
    fun normalizeTitle(title: String, content: String): String {
        val clean = title.replace(WHITESPACE, " ").trim().take(MAX_TITLE)
        if (clean.isNotEmpty()) return clean
        return deriveTitle(content).ifEmpty { UNTITLED }
    }

    /** 规范化标签：去空白、截断到 20 字、去重、最多 20 个 */
    fun sanitizeTags(tags: List<String>): List<String> =
        tags.map { it.replace(WHITESPACE, " ").trim().take(MAX_TAG) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_TAGS)

    /** 规范化正文：去掉首尾空白，截断到上限 */
    fun normalizeContent(content: String): String = content.trim().take(MAX_CONTENT)

    private val WHITESPACE = Regex("\\s+")
}
