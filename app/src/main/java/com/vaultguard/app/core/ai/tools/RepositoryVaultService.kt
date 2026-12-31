package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.video.VideoIndexStatus
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.model.FieldKind
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.VaultItem
import com.vaultguard.app.core.rag.KnowledgeCorpus
import com.vaultguard.app.core.rag.KnowledgeDoc
import com.vaultguard.app.core.storage.VaultRepository
import java.util.Calendar

/**
 * 用 [VaultRepository] 实现 [VaultService]：
 * - 账号检索只匹配非敏感字段（标题/用户名/网址/备注/标签/银行名/姓名/等），不匹配密码、证件号、完整卡号；
 * - accountCards 返回给 UI 的完整字段（含密码，供卡片复制），但 AccountSummary（给模型）不含任何密码；
 * - 媒体检索只覆盖相册图片与视频（不含备注图与回收站），写操作统一走带过滤的仓储方法。
 */
class RepositoryVaultService(private val repository: VaultRepository) : VaultService {

    override suspend fun searchAccounts(query: AccountQuery): List<AccountSummary> {
        val q = query.query?.trim()?.lowercase().orEmpty()
        val tag = query.tag?.trim()?.lowercase().orEmpty()
        val limit = query.limit.coerceIn(1, 50)
        return repository.items()
            .asSequence()
            .filter { it.type != ItemType.SECURE_NOTE }
            .filter { tag.isEmpty() || it.tags.any { t -> t.lowercase() == tag } }
            .filter { item ->
                if (q.isEmpty()) return@filter true
                val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
                val hay = searchableText(item)
                tokens.all { hay.contains(it) }
            }
            .sortedByDescending { it.updatedAt }
            .take(limit)
            .map { it.toSummary() }
            .toList()
    }

    override suspend fun accountCards(ids: List<String>): List<AccountCard> {
        if (ids.isEmpty()) return emptyList()
        val byId = repository.items().associateBy { it.id }
        return ids.mapNotNull { byId[it] }
            .filter { it.type != ItemType.SECURE_NOTE }
            .map { it.toCard() }
    }

    override suspend fun searchMedia(query: MediaQuery): List<MediaSummary> {
        val now = System.currentTimeMillis()
        val from = startOfRange(query.timeRange, now)
        val q = query.query?.trim()?.lowercase().orEmpty()
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val tags = query.tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val album = query.albumId?.trim().orEmpty()
        val limit = query.limit.coerceIn(1, 50)
        val candidates = repository.searchableMedia()
            .asSequence()
            .filter { entry ->
                when (query.mediaType) {
                    "photo" -> !entry.isVideo
                    "video" -> entry.isVideo
                    else -> true
                }
            }
            .filter { from == null || it.addedAt >= from }
            .filter { album.isEmpty() || it.album.equals(album, ignoreCase = true) }
            .filter { entry ->
                tags.isEmpty() || tags.all { t -> entry.tags.any { it.equals(t, ignoreCase = true) } }
            }
            .toList()

        // 视频除原有名称/标签/相册文本匹配外，还检索加密片段索引；命中片段按匹配度降序、同分按时间升序返回
        val ranked = candidates.mapNotNull { entry ->
            val index = if (entry.isVideo) repository.readVideoSegmentIndex(entry.id) else null
            val textMatch = tokens.isEmpty() || tokens.all { mediaSearchText(entry).contains(it) }
            val hits = if (entry.isVideo && tokens.isNotEmpty() && index != null) {
                VideoSegmentSearch.match(tokens, index.segments, VideoSegmentSearch.DEFAULT_MAX_HITS)
            } else {
                emptyList()
            }
            if (!textMatch && hits.isEmpty()) return@mapNotNull null
            RankedMedia(entry, hits, index, hits.maxOfOrNull { it.score } ?: 0)
        }
            .sortedWith(
                compareByDescending<RankedMedia> { it.hitScore > 0 }
                    .thenByDescending { it.hitScore }
                    .thenByDescending { it.entry.addedAt }
            )
            .take(limit)

        return ranked.map { it.entry.toSummary(it.index, it.hits) }
    }

    private data class RankedMedia(
        val entry: MediaEntry,
        val hits: List<MediaSegmentHit>,
        val index: VideoSegmentIndex?,
        val hitScore: Int
    )

    override suspend fun getVideoFrame(videoId: String, tMs: Long, maxEdge: Int): VideoFrame? =
        repository.readVideoFrame(videoId, tMs, maxEdge)

    override suspend fun videoIndexHint(): String {
        val videos = repository.searchableMedia().filter { it.isVideo }
        if (videos.isEmpty()) return ""
        var pending = 0
        var unindexed = 0
        for (video in videos) {
            val index = repository.readVideoSegmentIndex(video.id)
            when {
                index == null -> unindexed++
                index.status == VideoIndexStatus.QUEUED ||
                    index.status == VideoIndexStatus.RUNNING ||
                    index.status == VideoIndexStatus.PAUSED -> pending++
            }
        }
        return when {
            pending > 0 -> "索引中，可先播放或稍后搜索"
            unindexed > 0 -> "部分视频尚未建立 AI 索引，可在「加密视频」中手动建索引"
            else -> ""
        }
    }

    override suspend fun mediaByIds(ids: List<String>): List<MediaSummary> =
        repository.mediaByIds(ids)
            .filter { !it.isNoteImage && !it.isTrashed }
            .map { it.toSummary() }

    override suspend fun updateTags(ids: List<String>, add: List<String>, remove: List<String>): MediaUpdate {
        val allowed = allowedIds()
        val eligible = ids.filter { it in allowed }
        val missing = ids.filterNot { it in allowed }
        val changed = repository.updateMediaTags(eligible, add, remove)
        return MediaUpdate(changed, missing)
    }

    override suspend fun trashMedia(ids: List<String>): MediaUpdate {
        val allowed = allowedIds()
        val eligible = ids.filter { it in allowed }
        val missing = ids.filterNot { it in allowed }
        val changed = repository.trashMedia(eligible)
        return MediaUpdate(changed, missing)
    }

    override suspend fun addToAlbum(ids: List<String>, album: String): MediaUpdate {
        val allowed = allowedIds()
        val eligible = ids.filter { it in allowed }
        val missing = ids.filterNot { it in allowed }
        val changed = repository.setMediaAlbum(eligible, album)
        return MediaUpdate(changed, missing)
    }

    override suspend fun createAccount(request: NewAccountRequest): AccountCard {
        val item = VaultItem(
            type = request.type,
            title = request.title.trim(),
            username = request.username.trim(),
            password = request.password,
            url = request.url.trim(),
            bankName = request.bankName.trim(),
            branchName = request.branchName.trim(),
            cardNumber = request.cardNumber.trim(),
            cardHolder = request.cardHolder.trim(),
            realName = request.realName.trim(),
            idNumber = request.idNumber.trim(),
            note = request.note.trim(),
            tags = listOf("图片识别")
        )
        val saved = repository.addItem(item)
        return saved.toCard()
    }

    // ---------------- 笔记域（v1.11）：只通过仓储读写，不接触路径/密钥 ----------------

    override suspend fun searchNotes(query: NoteQuery): List<NoteSummary> =
        repository.searchNotes(query.query, query.tag, query.limit)

    override suspend fun noteCards(ids: List<String>): List<NoteCard> =
        repository.noteByIds(ids).map { it.toCard() }

    override suspend fun createNote(request: NewNoteRequest): NoteCard =
        repository.createNote(request.title, request.content, request.tags).toCard()

    override suspend fun updateNote(patch: NotePatch): NoteCard? =
        repository.updateNote(patch.id, patch.title, patch.content, patch.tags)?.toCard()

    override suspend fun trashNotes(ids: List<String>): NoteUpdate {
        if (ids.isEmpty()) return NoteUpdate(0, emptyList())
        val active = repository.noteMetas().filterNot { it.isTrashed }.map { it.id }.toSet()
        val eligible = ids.filter { it in active }
        val missing = ids.filterNot { it in active }
        val changed = repository.trashNotes(eligible)
        return NoteUpdate(changed, missing)
    }

    private fun Note.toCard(): NoteCard = NoteCard(
        id = id,
        title = title,
        content = content,
        tags = tags,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    // ---------------- 文件域（v1.12）：只通过仓储读写，不接触路径 / 密钥 ----------------

    override suspend fun searchFiles(query: FileQuery): List<FileSummary> =
        repository.searchFiles(query.query, query.folder, query.limit)

    override suspend fun fileCards(ids: List<String>): List<FileCard> =
        repository.fileMetaByIds(ids).map { it.toCard() }

    override suspend fun renameFile(id: String, name: String): FileCard? =
        repository.renameFile(id, name)?.toCard()

    override suspend fun moveFile(id: String, folder: String): FileCard? =
        repository.moveFile(id, folder)?.toCard()

    override suspend fun trashFiles(ids: List<String>): FileUpdate {
        if (ids.isEmpty()) return FileUpdate(0, emptyList())
        val active = repository.fileMetas().map { it.id }.toSet()
        val eligible = ids.filter { it in active }
        val missing = ids.filterNot { it in active }
        val changed = repository.trashFiles(eligible)
        return FileUpdate(changed, missing)
    }

    private fun FileMeta.toCard(): FileCard = FileCard(
        id = id,
        name = name,
        folder = folder,
        mime = mime,
        size = size,
        addedAt = addedAt,
        updatedAt = updatedAt
    )

    // ---------------- 本地 RAG（v1.13）：只通过仓储读取，语料不含密码等敏感字段 ----------------

    override suspend fun knowledgeDocs(): List<KnowledgeDoc> {
        val notes = repository.noteByIds(repository.noteMetas().map { it.id })
        val files = repository.fileMetas()
        val media = repository.searchableMedia().filterNot { it.isTrashed }
        val videoIndexes = HashMap<String, VideoSegmentIndex>()
        for (entry in media) {
            if (!entry.isVideo) continue
            runCatching { repository.readVideoSegmentIndex(entry.id) }.getOrNull()?.let { videoIndexes[entry.id] = it }
        }
        // v1.15：文本 / HTML / docx / xlsx / pptx 等可提取正文的文件解密取文本（内存缓存，锁库清空），进入 RAG 语料
        val fileTexts = runCatching { repository.fileTextsForRag() }.getOrDefault(emptyMap())
        return KnowledgeCorpus.build(
            items = repository.items(),
            notes = notes,
            files = files,
            media = media,
            videoIndexes = videoIndexes,
            fileTexts = fileTexts
        )
    }

    private suspend fun allowedIds(): Set<String> = repository.searchableMedia().map { it.id }.toSet()

    // ---------------- 聊天附件问答（v1.17） ----------------

    override suspend fun fileText(id: String): FileText? {
        val meta = repository.fileMetaByIds(listOf(id)).firstOrNull() ?: return null
        val view = runCatching { repository.previewFile(id) }.getOrNull()
            ?: return FileText(id = meta.id, name = meta.name, readable = false, message = "无法读取文件内容")
        if (!view.viewable) {
            return FileText(
                id = meta.id,
                name = meta.name,
                readable = false,
                message = view.message ?: "这类文件暂不支持提取文字"
            )
        }
        val text = view.text.trim()
        if (text.isEmpty()) {
            return FileText(id = meta.id, name = meta.name, readable = false, message = "文件里没有可提取的文字")
        }
        return FileText(id = meta.id, name = meta.name, text = text, readable = true)
    }

    override suspend fun mediaImageBytes(id: String): ByteArray? {
        val active = repository.mediaByIds(listOf(id)).firstOrNull() ?: return null
        if (active.isVideo || active.isTrashed || active.isNoteImage) return null
        return runCatching { repository.readMediaBytes(id) }.getOrNull()
    }

    /** 可检索的非敏感字段；完整卡号只取后四位，密码/证件号/OTP 密钥一律不参与匹配 */
    private fun searchableText(item: VaultItem): String = buildList {
        add(item.title)
        add(item.username)
        add(item.url)
        add(item.note)
        add(item.bankName)
        add(item.branchName)
        add(item.cardHolder)
        add(item.realName)
        add(item.identityOwner)
        add(item.otpIssuer)
        add(item.otpAccount)
        add(item.type.displayName)
        item.tags.forEach { add(it) }
        val tail = item.cardNumber.takeLast(4)
        if (tail.isNotBlank()) add(tail)
        item.customFields.forEach { field ->
            if (field.kind != FieldKind.SECRET) {
                add(field.label)
                add(field.value)
            }
        }
    }.joinToString(" ").lowercase()

    private fun mediaSearchText(entry: MediaEntry): String = buildList {
        add(entry.name)
        add(entry.aiCaption)
        add(entry.aiCategory)
        add(entry.album)
        add(entry.source)
        entry.tags.forEach { add(it) }
        entry.aiTags.forEach { add(it) }
    }.joinToString(" ").lowercase()

    private fun startOfRange(timeRange: String?, now: Long): Long? = when (timeRange?.lowercase()) {
        "today" -> Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        "last_week" -> now - 7L * 24 * 60 * 60 * 1000
        "last_month" -> now - 30L * 24 * 60 * 60 * 1000
        "last_year" -> now - 365L * 24 * 60 * 60 * 1000
        else -> null
    }

    private fun VaultItem.displayTitle(): String = title.ifBlank {
        when (type) {
            ItemType.PASSWORD -> username.ifBlank { url.ifBlank { type.displayName } }
            ItemType.CARD -> bankName.ifBlank { "银行卡" }
            ItemType.IDENTITY -> realName.ifBlank { "身份信息" }
            ItemType.OTP -> otpIssuer.ifBlank { otpAccount.ifBlank { "动态口令" } }
            else -> type.displayName
        }
    }

    private fun VaultItem.toSummary(): AccountSummary = AccountSummary(
        id = id,
        typeLabel = type.displayName,
        title = displayTitle(),
        subtitle = subtitle,
        tags = tags
    )

    /** UI 完整账号卡：密码/卡号/证件号等原值直接展示在卡片里（不做脱敏），由卡片提供复制 */
    private fun VaultItem.toCard(): AccountCard {
        val fields = ArrayList<AccountField>()
        fun add(label: String, value: String, secret: Boolean = false) {
            if (value.isNotBlank()) fields.add(AccountField(label = label, value = value, secret = secret))
        }
        when (type) {
            ItemType.PASSWORD -> {
                add("用户名", username)
                add("密码", password, secret = true)
                add("网址", url)
            }
            ItemType.CARD -> {
                add("开户行", bankName)
                add("支行", branchName)
                add("卡号", cardNumber, secret = true)
                add("持卡人", cardHolder)
            }
            ItemType.IDENTITY -> {
                add("归属", identityOwner)
                add("姓名", realName)
                add("证件号", idNumber, secret = true)
            }
            ItemType.OTP -> {
                add("发行方", otpIssuer)
                add("账户", otpAccount)
                add("密钥", otpSecret, secret = true)
            }
            ItemType.CUSTOM, ItemType.SECURE_NOTE -> Unit
        }
        customFields.forEach { field ->
            if (field.value.isNotBlank()) {
                fields.add(
                    AccountField(
                        label = field.label.ifBlank { "自定义字段" },
                        value = field.value,
                        secret = field.kind == FieldKind.SECRET
                    )
                )
            }
        }
        return AccountCard(
            id = id,
            typeLabel = type.displayName,
            title = displayTitle(),
            subtitle = subtitle,
            fields = fields,
            note = note,
            tags = tags
        )
    }

    private fun MediaEntry.toSummary(
        index: VideoSegmentIndex? = null,
        hits: List<MediaSegmentHit> = emptyList()
    ): MediaSummary = MediaSummary(
        id = id,
        name = name,
        isVideo = isVideo,
        size = size,
        addedAt = addedAt,
        durationMs = durationMs,
        source = source,
        tags = tags,
        album = album,
        aiCaption = aiCaption,
        matchedSegments = hits,
        videoIndexStatus = index?.status,
        videoIndexProcessed = index?.processedFrames ?: 0,
        videoIndexTotal = index?.totalFrames ?: 0
    )
}
