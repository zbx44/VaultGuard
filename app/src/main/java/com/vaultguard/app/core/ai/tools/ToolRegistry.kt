package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.RulePlanner
import com.vaultguard.app.core.model.ItemType
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 工具注册中心：
 * - [validate] 校验工具存在性与参数白名单 / 范围，并返回规范化后的参数；
 * - 规划阶段（ActionPlanParser）只接受 3 个白名单工具，其余工具（回收站删除、加相册）仅由结果卡/确认卡触发；
 * - 新增工具：写一个 ToolSpec 并加入 [createDefault] 即可，执行函数只允许调用 [VaultService]。
 */
class ToolRegistry(specs: List<ToolSpec>) {
    private val ordered = specs.toList()
    private val byName = ordered.associateBy { it.name }

    init {
        require(byName.size == ordered.size) { "工具名重复" }
    }

    fun spec(name: String): ToolSpec? = byName[name]

    fun all(): List<ToolSpec> = ordered

    fun plannerVisible(): List<ToolSpec> = ordered.filter { it.plannerVisible }

    /** 校验并规范化参数；失败返回中文原因，不抛异常 */
    fun validate(toolName: String, args: ActionArgs): ToolValidation {
        val spec = spec(toolName) ?: return ToolValidation.Invalid("未知工具：$toolName")
        val extra = usedFields(args) - spec.argSchema.keys
        if (extra.isNotEmpty()) {
            return ToolValidation.Invalid("工具 $toolName 不支持参数：${extra.joinToString("、")}")
        }
        return try {
            ToolValidation.Ok(
                when (toolName) {
                    TOOL_SEARCH_ACCOUNTS -> normalizeAccountArgs(args)
                    TOOL_SEARCH_MEDIA -> normalizeMediaArgs(args)
                    TOOL_UPDATE_TAGS -> normalizeUpdateTagsArgs(args)
                    TOOL_ADD_TO_ALBUM -> normalizeAddToAlbumArgs(args)
                    TOOL_TRASH_MEDIA -> normalizeTrashArgs(args)
                    TOOL_CREATE_ACCOUNT -> normalizeCreateAccountArgs(args)
                    else -> throw IllegalArgumentException("未知工具：$toolName")
                }
            )
        } catch (t: IllegalArgumentException) {
            ToolValidation.Invalid(t.message ?: "参数不合法")
        }
    }

    private fun usedFields(args: ActionArgs): Set<String> = buildSet {
        if (args.query != null) add("query")
        if (args.tag != null) add("tag")
        if (args.limit != null) add("limit")
        if (args.mediaType != null) add("mediaType")
        if (args.timeRange != null) add("timeRange")
        if (args.albumId != null) add("albumId")
        if (args.tags != null) add("tags")
        if (args.mediaIds != null) add("mediaIds")
        if (args.add != null) add("add")
        if (args.remove != null) add("remove")
        if (args.album != null) add("album")
        if (args.itemType != null) add("itemType")
        if (args.title != null) add("title")
        if (args.username != null) add("username")
        if (args.password != null) add("password")
        if (args.url != null) add("url")
        if (args.bankName != null) add("bankName")
        if (args.branchName != null) add("branchName")
        if (args.cardNumber != null) add("cardNumber")
        if (args.cardHolder != null) add("cardHolder")
        if (args.realName != null) add("realName")
        if (args.idNumber != null) add("idNumber")
        if (args.note != null) add("note")
    }

    private fun normalizeAccountArgs(args: ActionArgs): ActionArgs {
        val rawQuery = args.query?.trim()?.takeIf { it.isNotEmpty() }
        require(rawQuery == null || rawQuery.length <= 60) { "query 不能超过 60 字" }
        // 模型或用户可能把“密码/账号/帮我找一下”一起塞进 query，检索前剥离这些非关键词，避免匹配不到标题
        val query = RulePlanner.extractKeyword(rawQuery.orEmpty())
        val tag = args.tag?.trim()?.takeIf { it.isNotEmpty() }
        require(tag == null || tag.length <= 30) { "tag 不能超过 30 字" }
        require(args.limit == null || args.limit in 1..50) { "limit 必须在 1~50 之间" }
        return ActionArgs(query = query, tag = tag, limit = args.limit ?: 10)
    }

    private fun normalizeMediaArgs(args: ActionArgs): ActionArgs {
        val mediaType = (args.mediaType?.trim()?.takeIf { it.isNotEmpty() } ?: "any").lowercase()
        require(mediaType in MEDIA_TYPES) { "mediaType 只能是 photo / video / any" }
        val timeRange = (args.timeRange?.trim()?.takeIf { it.isNotEmpty() } ?: "all").lowercase()
        require(timeRange in TIME_RANGES) { "timeRange 只能是 today / last_week / last_month / last_year / all" }
        val query = args.query?.trim()?.takeIf { it.isNotEmpty() }
        require(query == null || query.length <= 60) { "query 不能超过 60 字" }
        val albumId = args.albumId?.trim()?.takeIf { it.isNotEmpty() }
        require(albumId == null || albumId.length <= 40) { "albumId 不能超过 40 字" }
        val tags = normalizeTags(args.tags)
        require(args.limit == null || args.limit in 1..50) { "limit 必须在 1~50 之间" }
        return ActionArgs(
            query = query,
            limit = args.limit ?: 20,
            mediaType = mediaType,
            timeRange = timeRange,
            albumId = albumId,
            tags = tags.ifEmpty { null }
        )
    }

    private fun normalizeUpdateTagsArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.mediaIds, "mediaIds")
        val add = normalizeTags(args.add)
        val remove = normalizeTags(args.remove)
        require(add.isNotEmpty() || remove.isNotEmpty()) { "至少需要 add 或 remove 之一" }
        val overlap = add.intersect(remove.toSet())
        require(overlap.isEmpty()) { "同一个标签不能既添加又删除：${overlap.joinToString("、")}" }
        return ActionArgs(mediaIds = ids, add = add.ifEmpty { null }, remove = remove.ifEmpty { null })
    }

    private fun normalizeAddToAlbumArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.mediaIds, "mediaIds")
        val album = args.album?.trim().orEmpty()
        require(album.isNotEmpty()) { "album 不能为空" }
        require(album.length <= 40) { "album 不能超过 40 字" }
        return ActionArgs(mediaIds = ids, album = album)
    }

    private fun normalizeTrashArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.mediaIds, "mediaIds")
        return ActionArgs(mediaIds = ids)
    }

    /** 新增个人信息条目：只接受从图片识别得到的字段，校验范围并补全默认标题 */
    private fun normalizeCreateAccountArgs(args: ActionArgs): ActionArgs {
        val type = when (args.itemType?.trim()?.lowercase().orEmpty().ifEmpty { "password" }) {
            "password", "account", "账号", "账号密码" -> "password"
            "card", "bank", "银行卡" -> "card"
            "identity", "id", "证件", "身份信息" -> "identity"
            "note", "custom", "其他", "其它", "备注", "其他备注" -> "note"
            else -> throw IllegalArgumentException("itemType 只能是 password / card / identity / note")
        }
        fun field(name: String, value: String?, max: Int, trim: Boolean = true): String? {
            val v = (if (trim) value?.trim() else value).orEmpty()
            require(v.length <= max) { "$name 不能超过 $max 字" }
            return v.takeIf { it.isNotEmpty() }
        }
        val title = field("title", args.title, 80)
        val username = field("username", args.username, 120)
        val password = field("password", args.password, 200, trim = false)
        val url = field("url", args.url, 300)
        val bankName = field("bankName", args.bankName, 60)
        val branchName = field("branchName", args.branchName, 80)
        val cardNumber = field("cardNumber", args.cardNumber, 64)
        val cardHolder = field("cardHolder", args.cardHolder, 60)
        val realName = field("realName", args.realName, 60)
        val idNumber = field("idNumber", args.idNumber, 40)
        val note = field("note", args.note, 500)
        val hasContent = listOf(username, password, url, bankName, branchName, cardNumber, cardHolder, realName, idNumber, note)
            .any { !it.isNullOrBlank() }
        require(title != null || hasContent) { "缺少可保存的条目内容" }
        val finalTitle = title ?: when (type) {
            "card" -> bankName?.let { "${it}银行卡" } ?: "银行卡"
            "identity" -> realName?.let { "$it 证件" } ?: "身份信息"
            "note" -> note?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(20)
                ?.takeIf { it.isNotEmpty() } ?: "其他备注"
            else -> username ?: "账号信息"
        }
        return ActionArgs(
            itemType = type,
            title = finalTitle.take(80),
            username = username,
            password = password,
            url = url,
            bankName = bankName,
            branchName = branchName,
            cardNumber = cardNumber,
            cardHolder = cardHolder,
            realName = realName,
            idNumber = idNumber,
            note = note
        )
    }

    private fun normalizeIds(raw: List<String>?, field: String): List<String> {
        require(!raw.isNullOrEmpty()) { "$field 不能为空" }
        val ids = raw.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(ids.isNotEmpty()) { "$field 不能为空" }
        require(ids.size <= 50) { "$field 一次最多 50 个" }
        require(ids.all { ID_PATTERN.matches(it) }) { "$field 含非法 ID" }
        return ids
    }

    private fun normalizeTags(raw: List<String>?): List<String> {
        if (raw == null) return emptyList()
        val tags = raw.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(tags.size <= 20) { "标签一次最多 20 个" }
        require(tags.all { it.length <= 20 }) { "单个标签不能超过 20 字" }
        return tags
    }

    companion object {
        const val TOOL_SEARCH_ACCOUNTS = "search_accounts"
        const val TOOL_SEARCH_MEDIA = "search_media"
        const val TOOL_UPDATE_TAGS = "update_tags"
        const val TOOL_ADD_TO_ALBUM = "add_to_album"
        const val TOOL_TRASH_MEDIA = "trash_media"
        const val TOOL_CREATE_ACCOUNT = "create_account"

        private val MEDIA_TYPES = setOf("photo", "video", "any")
        private val TIME_RANGES = setOf("today", "last_week", "last_month", "last_year", "all")
        private val ID_PATTERN = Regex("[A-Za-z0-9._:-]{1,64}")

        fun createDefault(): ToolRegistry = ToolRegistry(
            listOf(
                ToolSpec(
                    name = TOOL_SEARCH_ACCOUNTS,
                    description = "按关键词或标签检索账号/密码/银行卡/身份条目（只读；密码不进入模型视图）",
                    domain = ToolDomain.ACCOUNT,
                    keywords = listOf("账号", "密码", "账户", "登录", "银行卡", "证件", "account", "password"),
                    argSchema = mapOf(
                        "query" to ArgType.STRING,
                        "tag" to ArgType.STRING,
                        "limit" to ArgType.INT
                    ),
                    readOnly = true,
                    needConfirm = false,
                    execute = { args, service -> executeSearchAccounts(args, service) }
                ),
                ToolSpec(
                    name = TOOL_SEARCH_MEDIA,
                    description = "检索加密相册的图片/视频（只读；支持类型、关键词、时间范围、相册、标签过滤）",
                    domain = ToolDomain.MEDIA,
                    keywords = listOf("照片", "图片", "视频", "相册", "媒体", "photo", "video", "media"),
                    argSchema = mapOf(
                        "mediaType" to ArgType.STRING,
                        "query" to ArgType.STRING,
                        "timeRange" to ArgType.STRING,
                        "albumId" to ArgType.STRING,
                        "tags" to ArgType.STRING_LIST,
                        "limit" to ArgType.INT
                    ),
                    readOnly = true,
                    needConfirm = false,
                    execute = { args, service -> executeSearchMedia(args, service) }
                ),
                ToolSpec(
                    name = TOOL_UPDATE_TAGS,
                    description = "给图片/视频添加或移除标签（写操作，必须用户确认后执行）",
                    domain = ToolDomain.MEDIA,
                    keywords = listOf("标签", "打标签", "标记", "tag", "tags"),
                    argSchema = mapOf(
                        "mediaIds" to ArgType.STRING_LIST,
                        "add" to ArgType.STRING_LIST,
                        "remove" to ArgType.STRING_LIST
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    execute = { args, service -> executeUpdateTags(args, service) }
                ),
                // 以下两个工具只由结果卡/确认卡触发，ActionPlanParser 的规划白名单不含它们
                ToolSpec(
                    name = TOOL_ADD_TO_ALBUM,
                    description = "把图片/视频加入指定相册（写操作，必须用户确认后执行）",
                    domain = ToolDomain.MEDIA,
                    keywords = listOf("相册", "加入相册", "album"),
                    argSchema = mapOf(
                        "mediaIds" to ArgType.STRING_LIST,
                        "album" to ArgType.STRING
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    execute = { args, service -> executeAddToAlbum(args, service) }
                ),
                ToolSpec(
                    name = TOOL_TRASH_MEDIA,
                    description = "把图片/视频移入回收站（写操作，必须用户确认后执行，可恢复）",
                    domain = ToolDomain.MEDIA,
                    keywords = listOf("删除", "回收站", "移入回收站", "delete", "trash"),
                    argSchema = mapOf("mediaIds" to ArgType.STRING_LIST),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    execute = { args, service -> executeTrash(args, service) }
                ),
                // 由聊天里的图片识别结果触发（ActionPlanParser 规划白名单不含此工具）
                ToolSpec(
                    name = TOOL_CREATE_ACCOUNT,
                    description = "把图片识别出的信息新增为个人信息条目（写操作，必须用户确认后执行）",
                    domain = ToolDomain.ACCOUNT,
                    keywords = listOf("新增", "个人信息", "识别", "create", "account"),
                    argSchema = mapOf(
                        "itemType" to ArgType.STRING,
                        "title" to ArgType.STRING,
                        "username" to ArgType.STRING,
                        "password" to ArgType.STRING,
                        "url" to ArgType.STRING,
                        "bankName" to ArgType.STRING,
                        "branchName" to ArgType.STRING,
                        "cardNumber" to ArgType.STRING,
                        "cardHolder" to ArgType.STRING,
                        "realName" to ArgType.STRING,
                        "idNumber" to ArgType.STRING,
                        "note" to ArgType.STRING
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = false,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    execute = { args, service -> executeCreateAccount(args, service) }
                )
            )
        )

        private suspend fun executeSearchAccounts(args: ActionArgs, service: VaultService): ToolExecution {
            val query = AccountQuery(query = args.query, tag = args.tag, limit = args.limit ?: 10)
            val hits = service.searchAccounts(query)
            val cards = if (hits.isEmpty()) emptyList() else service.accountCards(hits.map { it.id })
            val modelView = buildJsonObject {
                put("tool", TOOL_SEARCH_ACCOUNTS)
                put("count", hits.size)
                putJsonArray("items") {
                    hits.forEach { hit ->
                        addJsonObject {
                            put("id", hit.id)
                            put("type", hit.typeLabel)
                            put("title", hit.title)
                            put("subtitle", hit.subtitle)
                            putJsonArray("tags") { hit.tags.forEach { add(it) } }
                        }
                    }
                }
                put("note", "密码等敏感值只在 UI 卡片中展示，不在模型视图中出现")
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Accounts(cards),
                text = if (hits.isEmpty()) {
                    "没有找到匹配的账号条目。可以换个关键词，或到「个人信息」手动查看。"
                } else {
                    "找到 ${hits.size} 条相关账号，完整信息见下方卡片（请从卡片复制，我不会复述密码）。"
                }
            )
        }

        private suspend fun executeSearchMedia(args: ActionArgs, service: VaultService): ToolExecution {
            val query = MediaQuery(
                mediaType = args.mediaType ?: "any",
                query = args.query,
                timeRange = args.timeRange,
                albumId = args.albumId,
                tags = args.tags.orEmpty(),
                limit = args.limit ?: 20
            )
            val items = service.searchMedia(query)
            val indexHint = if (query.mediaType != "photo" && items.isNotEmpty()) {
                runCatching { service.videoIndexHint() }.getOrDefault("")
            } else {
                ""
            }
            val modelView = buildJsonObject {
                put("tool", TOOL_SEARCH_MEDIA)
                put("count", items.size)
                put("mediaType", query.mediaType)
                if (indexHint.isNotBlank()) put("indexHint", indexHint)
                putJsonArray("items") {
                    items.forEach { item ->
                        addJsonObject {
                            put("id", item.id)
                            put("name", item.name)
                            put("kind", if (item.isVideo) "video" else "photo")
                            put("size", item.size)
                            put("addedAt", item.addedAt)
                            put("source", item.source)
                            put("album", item.album)
                            putJsonArray("tags") { item.tags.forEach { add(it) } }
                            if (item.aiCaption.isNotBlank()) put("caption", item.aiCaption.take(60))
                            if (item.isVideo) {
                                item.videoIndexStatus?.let { put("indexStatus", it.name) }
                                put("indexProcessed", item.videoIndexProcessed)
                                put("indexTotal", item.videoIndexTotal)
                                if (item.matchedSegments.isNotEmpty()) {
                                    putJsonArray("matchedSegments") {
                                        item.matchedSegments.forEach { hit ->
                                            addJsonObject {
                                                put("tMs", hit.tMs)
                                                put("timeSec", hit.tMs / 1000L)
                                                put("desc", hit.desc)
                                                putJsonArray("tags") { hit.tags.forEach { add(it) } }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }.toString()
            val label = when (query.mediaType) {
                "photo" -> "图片"
                "video" -> "视频"
                else -> "图片或视频"
            }
            val hintSuffix = if (indexHint.isNotBlank()) "（$indexHint）" else ""
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Media(items, query),
                text = if (items.isEmpty()) {
                    "没有找到匹配的$label。可以换个关键词或时间范围，或到「加密相册/加密视频」手动查看。$hintSuffix"
                } else {
                    "找到 ${items.size} 个匹配的$label，见下方卡片。$hintSuffix"
                }
            )
        }

        private suspend fun executeUpdateTags(args: ActionArgs, service: VaultService): ToolExecution {
            val ids = args.mediaIds.orEmpty()
            val add = args.add.orEmpty()
            val remove = args.remove.orEmpty()
            val result = service.updateTags(ids, add, remove)
            val changeText = buildString {
                if (add.isNotEmpty()) append("新增「${add.joinToString("、")}」")
                if (remove.isNotEmpty()) {
                    if (isNotEmpty()) append("，")
                    append("移除「${remove.joinToString("、")}」")
                }
            }
            val summary = "已为 ${result.changed} 个媒体$changeText"
            return ToolExecution(
                modelView = buildJsonObject {
                    put("tool", TOOL_UPDATE_TAGS)
                    put("updated", result.changed)
                    putJsonArray("missingIds") { result.missingIds.forEach { add(it) } }
                }.toString(),
                card = ResultCardData.WriteDone(summary, ids, result.changed),
                text = if (result.missingIds.isEmpty()) summary else "$summary（${result.missingIds.size} 个未找到或已删除）"
            )
        }

        private suspend fun executeAddToAlbum(args: ActionArgs, service: VaultService): ToolExecution {
            val ids = args.mediaIds.orEmpty()
            val album = args.album.orEmpty()
            val result = service.addToAlbum(ids, album)
            val summary = "已把 ${result.changed} 个媒体加入相册「$album」"
            return ToolExecution(
                modelView = buildJsonObject {
                    put("tool", TOOL_ADD_TO_ALBUM)
                    put("updated", result.changed)
                    put("album", album)
                }.toString(),
                card = ResultCardData.WriteDone(summary, ids, result.changed),
                text = summary
            )
        }

        private suspend fun executeTrash(args: ActionArgs, service: VaultService): ToolExecution {
            val ids = args.mediaIds.orEmpty()
            val result = service.trashMedia(ids)
            val summary = "已把 ${result.changed} 个媒体移入回收站（可恢复）"
            return ToolExecution(
                modelView = buildJsonObject {
                    put("tool", TOOL_TRASH_MEDIA)
                    put("trashed", result.changed)
                    putJsonArray("missingIds") { result.missingIds.forEach { add(it) } }
                }.toString(),
                card = ResultCardData.WriteDone(summary, ids, result.changed),
                text = summary
            )
        }

        private suspend fun executeCreateAccount(args: ActionArgs, service: VaultService): ToolExecution {
            val type = when (args.itemType) {
                "card" -> ItemType.CARD
                "identity" -> ItemType.IDENTITY
                "note" -> ItemType.CUSTOM
                else -> ItemType.PASSWORD
            }
            val card = service.createAccount(
                NewAccountRequest(
                    type = type,
                    title = args.title.orEmpty(),
                    username = args.username.orEmpty(),
                    password = args.password.orEmpty(),
                    url = args.url.orEmpty(),
                    bankName = args.bankName.orEmpty(),
                    branchName = args.branchName.orEmpty(),
                    cardNumber = args.cardNumber.orEmpty(),
                    cardHolder = args.cardHolder.orEmpty(),
                    realName = args.realName.orEmpty(),
                    idNumber = args.idNumber.orEmpty(),
                    note = args.note.orEmpty()
                )
            )
            val summary = "已保存到「个人信息」：${card.title}（${card.typeLabel}，已加密）"
            // 模型视图不含任何密码/卡号/证件号原文
            val modelView = buildJsonObject {
                put("tool", TOOL_CREATE_ACCOUNT)
                put("createdId", card.id)
                put("type", card.typeLabel)
                put("title", card.title)
                put("note", "敏感字段已加密保存，不在模型视图中出现")
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Accounts(listOf(card)),
                text = summary,
                createdId = card.id
            )
        }
    }
}
