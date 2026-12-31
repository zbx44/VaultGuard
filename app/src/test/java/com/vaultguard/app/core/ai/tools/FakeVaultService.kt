package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.note.NoteFulltext
import com.vaultguard.app.core.rag.KnowledgeDoc

/** 测试用内存 VaultService：不依赖 Android / 真实存储，记录调用并支持基本筛选 */
open class FakeVaultService : VaultService {
    val accounts = mutableListOf<AccountCard>()
    val media = mutableListOf<MediaSummary>()

    val accountQueries = mutableListOf<AccountQuery>()
    val mediaQueries = mutableListOf<MediaQuery>()
    val updateTagsCalls = mutableListOf<Triple<List<String>, List<String>, List<String>>>()
    val trashCalls = mutableListOf<List<String>>()
    val albumCalls = mutableListOf<Pair<List<String>, String>>()

    /** 安全取帧的 fake 实现：测试可注入返回的帧（默认无帧） */
    var videoFrameProvider: (videoId: String, tMs: Long, maxEdge: Int) -> VideoFrame? =
        { _, _, _ -> null }
    val videoFrameCalls = mutableListOf<Pair<String, Long>>()
    var indexHint: String = ""

    override suspend fun getVideoFrame(videoId: String, tMs: Long, maxEdge: Int): VideoFrame? {
        videoFrameCalls.add(videoId to tMs)
        return videoFrameProvider(videoId, tMs, maxEdge)
    }

    override suspend fun videoIndexHint(): String = indexHint

    override suspend fun searchAccounts(query: AccountQuery): List<AccountSummary> {
        accountQueries.add(query)
        return accounts.asSequence()
            .filter { a -> query.tag == null || a.tags.any { it.equals(query.tag, true) } }
            .filter { a ->
                query.query.isNullOrBlank() ||
                    a.title.contains(query.query, true) || a.subtitle.contains(query.query, true)
            }
            .take(query.limit)
            .map { AccountSummary(it.id, it.typeLabel, it.title, it.subtitle, it.tags) }
            .toList()
    }

    override suspend fun accountCards(ids: List<String>): List<AccountCard> {
        val byId = accounts.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    override suspend fun searchMedia(query: MediaQuery): List<MediaSummary> {
        mediaQueries.add(query)
        return media.asSequence()
            .filter { m ->
                when (query.mediaType) {
                    "photo" -> !m.isVideo
                    "video" -> m.isVideo
                    else -> true
                }
            }
            .filter { m -> query.tags.isEmpty() || query.tags.all { t -> m.tags.any { it.equals(t, true) } } }
            .take(query.limit)
            .map { it.copy() }
            .toList()
    }

    override suspend fun mediaByIds(ids: List<String>): List<MediaSummary> {
        val byId = media.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    override suspend fun updateTags(ids: List<String>, add: List<String>, remove: List<String>): MediaUpdate {
        updateTagsCalls.add(Triple(ids, add, remove))
        var changed = 0
        for ((index, m) in media.withIndex()) {
            if (m.id !in ids) continue
            val tags = (m.tags.filterNot { it in remove || it in add } + add).distinct()
            if (tags != m.tags) {
                media[index] = m.copy(tags = tags)
                changed++
            }
        }
        return MediaUpdate(changed, ids.filterNot { id -> media.any { it.id == id } })
    }

    override suspend fun trashMedia(ids: List<String>): MediaUpdate {
        trashCalls.add(ids)
        var changed = 0
        val removed = mutableListOf<MediaSummary>()
        for (id in ids) {
            val index = media.indexOfFirst { it.id == id }
            if (index >= 0) {
                removed.add(media.removeAt(index))
                changed++
            }
        }
        removedIds.addAll(removed.map { it.id })
        return MediaUpdate(changed, ids.filterNot { id -> removed.any { it.id == id } })
    }

    override suspend fun addToAlbum(ids: List<String>, album: String): MediaUpdate {
        albumCalls.add(ids to album)
        var changed = 0
        for ((index, m) in media.withIndex()) {
            if (m.id !in ids) continue
            if (m.album != album) {
                media[index] = m.copy(album = album)
                changed++
            }
        }
        return MediaUpdate(changed, ids.filterNot { id -> media.any { it.id == id } })
    }

    /** 已被移入回收站（用于断言写操作确实执行过） */
    val removedIds = mutableListOf<String>()

    val createCalls = mutableListOf<NewAccountRequest>()

    override suspend fun createAccount(request: NewAccountRequest): AccountCard {
        createCalls.add(request)
        val typeLabel = when (request.type) {
            ItemType.CARD -> "银行卡"
            ItemType.IDENTITY -> "身份信息"
            ItemType.CUSTOM -> "自定义"
            else -> "账号密码"
        }
        val fields = when (request.type) {
            ItemType.CARD -> listOf(
                AccountField("开户行", request.bankName, false),
                AccountField("支行", request.branchName, false),
                AccountField("卡号", request.cardNumber, true),
                AccountField("持卡人", request.cardHolder, false)
            )
            ItemType.IDENTITY -> listOf(
                AccountField("归属", "本人", false),
                AccountField("姓名", request.realName, false),
                AccountField("证件号", request.idNumber, true)
            )
            ItemType.CUSTOM -> emptyList()
            else -> listOf(
                AccountField("用户名", request.username, false),
                AccountField("密码", request.password, true),
                AccountField("网址", request.url, false)
            )
        }.filter { it.value.isNotBlank() }
        val card = AccountCard(
            id = "item-${accounts.size + 1}",
            typeLabel = typeLabel,
            title = request.title,
            subtitle = request.username.ifBlank { request.bankName.ifBlank { request.realName } },
            fields = fields,
            note = request.note,
            tags = listOf("图片识别")
        )
        accounts.add(card)
        return card
    }

    // ---------------- 笔记域 fake（内存列表，供笔记工具单测） ----------------

    val notes = mutableListOf<Note>()
    val noteQueries = mutableListOf<NoteQuery>()
    val createNoteCalls = mutableListOf<NewNoteRequest>()
    val updateNoteCalls = mutableListOf<NotePatch>()
    val trashNoteCalls = mutableListOf<List<String>>()
    private var noteSeq = 0

    override suspend fun searchNotes(query: NoteQuery): List<NoteSummary> {
        noteQueries.add(query)
        val q = query.query?.trim()?.lowercase().orEmpty()
        val tag = query.tag?.trim().orEmpty()
        return notes.asSequence()
            .filter { !it.isTrashed }
            .filter { tag.isEmpty() || (it.tags + it.aiTags).any { t -> t.equals(tag, ignoreCase = true) } }
            .filter { note ->
                q.isEmpty() || note.title.lowercase().contains(q) ||
                    note.content.lowercase().contains(q) ||
                    note.aiSummary.lowercase().contains(q) ||
                    (note.tags + note.aiTags).any { it.lowercase().contains(q) }
            }
            .sortedByDescending { it.updatedAt }
            .take(query.limit)
            .map { note ->
                NoteSummary(
                    id = note.id,
                    title = note.title,
                    snippet = NoteFulltext.snippet(note.content, query.query),
                    tags = note.tags,
                    updatedAt = note.updatedAt,
                    charCount = note.content.length,
                    aiSummary = note.aiSummary,
                    aiTags = note.aiTags
                )
            }
            .toList()
    }

    override suspend fun noteCards(ids: List<String>): List<NoteCard> {
        val active = notes.filter { !it.isTrashed }.associateBy { it.id }
        return ids.mapNotNull { active[it]?.toCard() }
    }

    override suspend fun createNote(request: NewNoteRequest): NoteCard {
        createNoteCalls.add(request)
        val now = 1_000L + noteSeq
        val content = NoteFulltext.normalizeContent(request.content)
        val note = Note(
            id = "note-${++noteSeq}",
            title = NoteFulltext.normalizeTitle(request.title, content),
            content = content,
            tags = NoteFulltext.sanitizeTags(request.tags),
            createdAt = now,
            updatedAt = now
        )
        notes.add(note)
        return note.toCard()
    }

    override suspend fun updateNote(patch: NotePatch): NoteCard? {
        updateNoteCalls.add(patch)
        val index = notes.indexOfFirst { it.id == patch.id && !it.isTrashed }
        if (index < 0) return null
        val existing = notes[index]
        val updated = existing.copy(
            title = patch.title?.trim()?.takeIf { it.isNotEmpty() } ?: existing.title,
            content = patch.content?.let { NoteFulltext.normalizeContent(it) } ?: existing.content,
            tags = patch.tags?.let { NoteFulltext.sanitizeTags(it) } ?: existing.tags,
            updatedAt = existing.updatedAt + 1
        )
        notes[index] = updated
        return updated.toCard()
    }

    override suspend fun trashNotes(ids: List<String>): NoteUpdate {
        trashNoteCalls.add(ids)
        var changed = 0
        val missing = mutableListOf<String>()
        for (id in ids) {
            val index = notes.indexOfFirst { it.id == id && !it.isTrashed }
            if (index < 0) {
                missing.add(id)
                continue
            }
            notes[index] = notes[index].copy(deletedAt = 2_000L)
            changed++
        }
        return NoteUpdate(changed, missing)
    }

    private fun Note.toCard(): NoteCard = NoteCard(id, title, content, tags, createdAt, updatedAt)

    // ---------------- 文件域 fake（内存列表，供文件工具单测） ----------------

    val files = mutableListOf<FileMeta>()
    val fileQueries = mutableListOf<FileQuery>()
    val renameFileCalls = mutableListOf<Pair<String, String>>()
    val moveFileCalls = mutableListOf<Pair<String, String>>()
    val trashFileCalls = mutableListOf<List<String>>()

    override suspend fun searchFiles(query: FileQuery): List<FileSummary> {
        fileQueries.add(query)
        val q = query.query?.trim()?.lowercase().orEmpty()
        val folder = query.folder?.let { FileSearch.normalizeFolder(it) }.orEmpty()
        return files.asSequence()
            .filter { !it.isTrashed }
            .filter { FileSearch.inFolder(it.folder, folder) }
            .filter { f ->
                q.isEmpty() || f.name.lowercase().contains(q) ||
                    f.folder.lowercase().contains(q) ||
                    f.aiSummary.lowercase().contains(q) ||
                    f.aiTags.any { it.lowercase().contains(q) } ||
                    FileSearch.typeLabel(f.name, f.mime).lowercase().contains(q)
            }
            .sortedByDescending { it.updatedAt }
            .take(query.limit)
            .map { FileSummary(it.id, it.name, it.folder, it.mime, it.size, it.updatedAt, tags = it.aiTags, aiSummary = it.aiSummary) }
            .toList()
    }

    override suspend fun fileCards(ids: List<String>): List<FileCard> {
        val active = files.filter { !it.isTrashed }.associateBy { it.id }
        return ids.mapNotNull { active[it] }.map { it.toCard() }
    }

    override suspend fun renameFile(id: String, name: String): FileCard? {
        renameFileCalls.add(id to name)
        val index = files.indexOfFirst { it.id == id && !it.isTrashed }
        if (index < 0) return null
        val clean = FileSearch.sanitizeName(name)
        if (clean.isEmpty()) return null
        val updated = files[index].copy(name = clean, updatedAt = files[index].updatedAt + 1)
        files[index] = updated
        return updated.toCard()
    }

    override suspend fun moveFile(id: String, folder: String): FileCard? {
        moveFileCalls.add(id to folder)
        val index = files.indexOfFirst { it.id == id && !it.isTrashed }
        if (index < 0) return null
        val updated = files[index].copy(
            folder = FileSearch.normalizeFolder(folder),
            updatedAt = files[index].updatedAt + 1
        )
        files[index] = updated
        return updated.toCard()
    }

    override suspend fun trashFiles(ids: List<String>): FileUpdate {
        trashFileCalls.add(ids)
        var changed = 0
        val missing = mutableListOf<String>()
        for (id in ids) {
            val index = files.indexOfFirst { it.id == id && !it.isTrashed }
            if (index < 0) {
                missing.add(id)
                continue
            }
            files[index] = files[index].copy(deletedAt = 3_000L)
            changed++
        }
        return FileUpdate(changed, missing)
    }

    private fun FileMeta.toCard(): FileCard = FileCard(id, name, folder, mime, size, addedAt, updatedAt)

    // ---------------- 本地 RAG（v1.13） ----------------

    /** 测试设定知识语料；knowledgeDocsCalls 记录工具是否真的取过语料 */
    val knowledgeDocs = mutableListOf<KnowledgeDoc>()
    var knowledgeDocsCalls = 0

    override suspend fun knowledgeDocs(): List<KnowledgeDoc> {
        knowledgeDocsCalls++
        return knowledgeDocs.toList()
    }
}
