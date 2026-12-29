package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.model.ItemType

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
}
