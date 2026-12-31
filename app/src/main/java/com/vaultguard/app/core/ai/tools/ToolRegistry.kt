package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.action.ArgValue
import com.vaultguard.app.core.ai.action.RulePlanner
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.ItemType
import com.vaultguard.app.core.note.NoteFulltext
import com.vaultguard.app.core.rag.LocalRag
import com.vaultguard.app.core.rag.RagAnswerer
import com.vaultguard.app.core.rag.RagHit
import com.vaultguard.app.core.rag.RagPrompts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Locale

/**
 * 工具注册中心（spec 驱动）：
 * - [validate] 按 ToolSpec.argSchema 校验参数白名单并做业务范围规范化，返回规范化后的参数；
 * - 规划阶段（ActionPlanParser）只接受 plannerVisible 的工具，且参数约束同样从 ToolSpec 派生；
 * - 确认卡目标与文案由 ToolSpec.resolveTargets / confirmSummary 提供，执行器不感知具体工具；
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
        val unknown = args.fieldNames() - spec.argSchema.keys
        if (unknown.isNotEmpty()) {
            return ToolValidation.Invalid("工具 $toolName 不支持参数：${unknown.joinToString("、")}")
        }
        return try {
            val normalized = when (toolName) {
                TOOL_SEARCH_ACCOUNTS -> normalizeAccountArgs(args)
                TOOL_SEARCH_MEDIA -> normalizeMediaArgs(args)
                TOOL_UPDATE_TAGS -> normalizeUpdateTagsArgs(args)
                TOOL_ADD_TO_ALBUM -> normalizeAddToAlbumArgs(args)
                TOOL_TRASH_MEDIA -> normalizeTrashArgs(args)
                TOOL_CREATE_ACCOUNT -> normalizeCreateAccountArgs(args)
                TOOL_SEARCH_FILES -> normalizeSearchFilesArgs(args)
                TOOL_RENAME_FILE -> normalizeRenameFileArgs(args)
                TOOL_MOVE_FILE -> normalizeMoveFileArgs(args)
                TOOL_DELETE_FILE -> normalizeDeleteFileArgs(args)
                TOOL_ASK_VAULT -> normalizeAskVaultArgs(args)
                else -> normalizeGenericArgs(spec, args)
            }
            spec.validateArgs?.invoke(normalized)?.let { return ToolValidation.Invalid(it) }
            ToolValidation.Ok(normalized)
        } catch (t: IllegalArgumentException) {
            ToolValidation.Invalid(t.message ?: "参数不合法")
        }
    }

    /**
     * 未内置专用规范化器的新工具：按 ToolSpec 做必填与参数约束校验（长度 / 枚举 / 整数范围 / 列表大小），
     * 保证直接调用 ToolExecutor（不经过 ActionPlanParser）时同样受 spec 约束。
     */
    private fun normalizeGenericArgs(spec: ToolSpec, args: ActionArgs): ActionArgs {
        spec.requiredArgs.forEach { name ->
            val value = args.value(name)
            require(value != null) { "$name 不能为空" }
            when (value) {
                is ArgValue.Text -> require(value.value.isNotBlank()) { "$name 不能为空" }
                is ArgValue.Items -> require(value.value.isNotEmpty()) { "$name 不能为空" }
                is ArgValue.Number -> Unit
            }
        }
        for (name in args.fieldNames()) {
            when (val value = args.value(name)) {
                is ArgValue.Text -> {
                    val max = spec.argMaxLengths[name] ?: DEFAULT_ARG_MAX_LENGTH
                    require(value.value.length <= max) { "$name 不能超过 $max 字" }
                    spec.argChoices[name]?.let { choices ->
                        require(value.value.lowercase(Locale.ROOT) in choices) {
                            "$name 只能是 ${choices.joinToString(" / ")}"
                        }
                    }
                }
                is ArgValue.Number -> {
                    val range = spec.argIntRanges[name] ?: DEFAULT_INT_RANGE
                    require(value.value in range) { "$name 必须在 ${range.first}..${range.last} 之间" }
                }
                is ArgValue.Items -> {
                    val maxSize = spec.argListMaxSize[name] ?: DEFAULT_LIST_MAX_SIZE
                    require(value.value.size <= maxSize) { "$name 最多 $maxSize 项" }
                    val itemMax = spec.argListItemMax[name] ?: DEFAULT_LIST_ITEM_MAX
                    require(value.value.all { it.length <= itemMax }) { "$name 中的值不能超过 $itemMax 字" }
                }
                null -> Unit
            }
        }
        return args
    }

    private fun normalizeAccountArgs(args: ActionArgs): ActionArgs {
        val rawQuery = args.query?.trim()?.takeIf { it.isNotEmpty() }
        require(rawQuery == null || rawQuery.length <= 60) { "query 不能超过 60 字" }
        // 模型或用户可能把“密码/账号/帮我找一下”一起塞进 query，检索前剥离这些非关键词，避免匹配不到标题
        val query = RulePlanner.extractKeyword(rawQuery.orEmpty())
        val tag = args.tag?.trim()?.takeIf { it.isNotEmpty() }
        require(tag == null || tag.length <= 30) { "tag 不能超过 30 字" }
        require(args.limit == null || args.limit in 1..50) { "limit 必须在 1~50 之间" }
        return args.copy(query = query, tag = tag, limit = args.limit ?: 10)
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
        return args.copy(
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
        return args.copy(mediaIds = ids, add = add.ifEmpty { null }, remove = remove.ifEmpty { null })
    }

    private fun normalizeAddToAlbumArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.mediaIds, "mediaIds")
        val album = args.album?.trim().orEmpty()
        require(album.isNotEmpty()) { "album 不能为空" }
        require(album.length <= 40) { "album 不能超过 40 字" }
        return args.copy(mediaIds = ids, album = album)
    }

    private fun normalizeTrashArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.mediaIds, "mediaIds")
        return args.copy(mediaIds = ids)
    }

    /** 文件 ID 校验：与媒体 ID 同样的白名单字符与长度上限（UUID 等） */
    private fun normalizeFileId(raw: String?, field: String): String {
        val id = raw?.trim().orEmpty()
        require(id.isNotEmpty()) { "$field 不能为空" }
        require(id.length <= 64 && ID_PATTERN.matches(id)) { "$field 含非法 ID" }
        return id
    }

    private fun normalizeSearchFilesArgs(args: ActionArgs): ActionArgs {
        val query = args.query?.trim()?.takeIf { it.isNotEmpty() }
        require(query == null || query.length <= FileSearch.MAX_QUERY) {
            "query 不能超过 ${FileSearch.MAX_QUERY} 字"
        }
        val rawFolder = args.text("folder")?.trim()?.takeIf { it.isNotEmpty() }
        require(rawFolder == null || rawFolder.length <= FileSearch.MAX_FOLDER) {
            "folder 不能超过 ${FileSearch.MAX_FOLDER} 字"
        }
        val folder = rawFolder?.let { FileSearch.normalizeFolder(it) }
        require(args.limit == null || args.limit in 1..50) { "limit 必须在 1~50 之间" }
        val normalized = args.copy(query = query, limit = args.limit ?: 20)
        return if (folder == null) normalized else normalized.withValue("folder", ArgValue.Text(folder))
    }

    private fun normalizeRenameFileArgs(args: ActionArgs): ActionArgs {
        val fileId = normalizeFileId(args.text("fileId"), "fileId")
        val rawName = args.text("newName")?.trim().orEmpty()
        require(rawName.isNotEmpty()) { "newName 不能为空" }
        require(rawName.length <= FileSearch.MAX_NAME) { "newName 不能超过 ${FileSearch.MAX_NAME} 字" }
        require(FileSearch.isValidName(rawName)) { "newName 不能包含 / \\ : * ? \" < > | 等字符" }
        return args.withValue("fileId", ArgValue.Text(fileId)).withValue("newName", ArgValue.Text(rawName))
    }

    private fun normalizeMoveFileArgs(args: ActionArgs): ActionArgs {
        val fileId = normalizeFileId(args.text("fileId"), "fileId")
        val rawFolder = args.text("folder")?.trim().orEmpty()
        require(rawFolder.isNotEmpty()) { "folder 不能为空（移到根目录请写「根目录」）" }
        require(rawFolder.length <= FileSearch.MAX_FOLDER) { "folder 不能超过 ${FileSearch.MAX_FOLDER} 字" }
        val folder = FileSearch.normalizeFolder(rawFolder)
        // 根目录归一为空串；参数里回写「根目录」，保证确认时再次校验仍是非空且语义不变
        val stored = folder.ifEmpty { FileSearch.ROOT_LABEL }
        return args.withValue("fileId", ArgValue.Text(fileId)).withValue("folder", ArgValue.Text(stored))
    }

    private fun normalizeDeleteFileArgs(args: ActionArgs): ActionArgs {
        val ids = normalizeIds(args.items("fileIds"), "fileIds")
        return args.withValue("fileIds", ArgValue.Items(ids))
    }

    /** 本地 RAG 提问：question 去掉首尾空白并限制长度，limit 默认 5（最多 10 条来源） */
    private fun normalizeAskVaultArgs(args: ActionArgs): ActionArgs {
        val question = args.text("question")?.trim().orEmpty()
        require(question.isNotEmpty()) { "question 不能为空" }
        require(question.length <= RagPrompts.MAX_QUESTION) { "question 不能超过 ${RagPrompts.MAX_QUESTION} 字" }
        require(args.limit == null || args.limit in 1..LocalRag.MAX_LIMIT) {
            "limit 必须在 1..${LocalRag.MAX_LIMIT} 之间"
        }
        return args
            .withValue("question", ArgValue.Text(question))
            .withValue("limit", ArgValue.Number(args.limit ?: LocalRag.DEFAULT_LIMIT))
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
        return args.copy(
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
        const val TOOL_SEARCH_NOTES = "search_notes"
        const val TOOL_CREATE_NOTE = "create_note"
        const val TOOL_UPDATE_NOTE = "update_note"
        const val TOOL_DELETE_NOTE = "delete_note"
        const val TOOL_SEARCH_FILES = "search_files"
        const val TOOL_RENAME_FILE = "rename_file"
        const val TOOL_MOVE_FILE = "move_file"
        const val TOOL_DELETE_FILE = "delete_file"
        const val TOOL_ASK_VAULT = "ask_vault"

        /** 通用参数校验默认值（与 ActionPlanParser 保持一致） */
        private const val DEFAULT_ARG_MAX_LENGTH = 60
        private const val DEFAULT_LIST_ITEM_MAX = 64
        private const val DEFAULT_LIST_MAX_SIZE = 50
        private val DEFAULT_INT_RANGE = 1..50

        private val MEDIA_TYPES = setOf("photo", "video", "any")
        private val TIME_RANGES = setOf("today", "last_week", "last_month", "last_year", "all")
        private val ID_PATTERN = Regex("[A-Za-z0-9._:-]{1,64}")

        fun createDefault(ragAnswerer: RagAnswerer? = null): ToolRegistry = ToolRegistry(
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
                    guide = "- search_accounts|query=名称 ：查账号/密码/银行卡/证件，query 是条目或网站名称，不要带“密码、账号、用户名”等词",
                    argMaxLengths = mapOf("query" to 60, "tag" to 30),
                    argIntRanges = mapOf("limit" to 1..50),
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
                    guide = "- search_media|mediaType=photo|query=关键词|timeRange=last_week ：找照片或视频；mediaType 可选 photo/video/any，timeRange 可选 today/last_week/last_month/last_year/all（不需要的参数可省略）",
                    argMaxLengths = mapOf("query" to 60, "albumId" to 40),
                    argChoices = mapOf("mediaType" to MEDIA_TYPES, "timeRange" to TIME_RANGES),
                    argIntRanges = mapOf("limit" to 1..50),
                    argListItemMax = mapOf("tags" to 20),
                    argListMaxSize = mapOf("tags" to 20),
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
                    risk = ToolRisk.LOW,
                    guide = "- update_tags|mediaIds=m-1,m-2|add=标签|remove=标签 ：给图片/视频加或去标签，mediaIds 只能用用户原话里出现的 ID",
                    argListItemMax = mapOf("add" to 20, "remove" to 20),
                    argListMaxSize = mapOf("mediaIds" to 50, "add" to 20, "remove" to 20),
                    validateArgs = { args ->
                        when {
                            args.mediaIds.isNullOrEmpty() -> "update_tags 缺少 mediaIds"
                            args.add.isNullOrEmpty() && args.remove.isNullOrEmpty() -> "update_tags 需要 add 或 remove"
                            else -> null
                        }
                    },
                    resolveTargets = { args, service -> resolveMediaTargets(args, service) },
                    confirmSummary = { args, targets -> summarizeUpdateTags(args, targets) },
                    execute = { args, service -> executeUpdateTags(args, service) }
                ),
                // ---------------- 笔记域（v1.11）：search_notes / create_note / update_note / delete_note ----------------
                ToolSpec(
                    name = TOOL_SEARCH_NOTES,
                    description = "按关键词或标签检索加密笔记（只读；返回标题、命中片段、AI 摘要与标签）",
                    domain = ToolDomain.NOTE,
                    keywords = listOf("笔记", "记录", "备忘", "note"),
                    argSchema = mapOf(
                        "query" to ArgType.STRING,
                        "tag" to ArgType.STRING,
                        "limit" to ArgType.INT
                    ),
                    readOnly = true,
                    needConfirm = false,
                    guide = "- search_notes|query=关键词 ：查笔记，query 是标题、正文或 AI 摘要里的关键词；不带 query 可列出最近笔记",
                    argMaxLengths = mapOf("query" to 60, "tag" to 30),
                    argIntRanges = mapOf("limit" to 1..50),
                    execute = { args, service -> executeSearchNotes(args, service) }
                ),
                ToolSpec(
                    name = TOOL_CREATE_NOTE,
                    description = "新建一条加密笔记（写操作，必须用户确认后执行）",
                    domain = ToolDomain.NOTE,
                    keywords = listOf("笔记", "记录", "记一下", "note"),
                    argSchema = mapOf(
                        "title" to ArgType.STRING,
                        "content" to ArgType.STRING,
                        "tags" to ArgType.STRING_LIST
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.MEDIUM,
                    guide = "- create_note|title=标题|content=正文|tags=标签 ：新建笔记；用户说“记一下/帮我记”时用，正文保留用户原话，没有标题可省略",
                    argMaxLengths = mapOf("title" to 80, "content" to 10000),
                    argListItemMax = mapOf("tags" to 20),
                    argListMaxSize = mapOf("tags" to 20),
                    allowPathLikeArgs = setOf("content"),
                    validateArgs = { args ->
                        if (args.title.isNullOrBlank() && args.text("content").isNullOrBlank()) {
                            "create_note 需要 title 或 content 之一"
                        } else null
                    },
                    auditExcludedArgs = setOf("content"),
                    resolveTargets = { _, _ -> emptyList() },
                    confirmSummary = { args, _ -> summarizeCreateNote(args) },
                    execute = { args, service -> executeCreateNote(args, service) }
                ),
                ToolSpec(
                    name = TOOL_UPDATE_NOTE,
                    description = "修改已有笔记的标题、正文或标签（写操作，必须用户确认后执行）",
                    domain = ToolDomain.NOTE,
                    keywords = listOf("修改笔记", "改笔记", "更新笔记", "note"),
                    argSchema = mapOf(
                        "noteId" to ArgType.STRING,
                        "title" to ArgType.STRING,
                        "content" to ArgType.STRING,
                        "tags" to ArgType.STRING_LIST
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.MEDIUM,
                    guide = "- update_note|noteId=ID|content=新正文 （可加 title / tags）：改笔记，noteId 只能用用户原话或笔记卡片里的 ID",
                    argMaxLengths = mapOf("noteId" to 64, "title" to 80, "content" to 10000),
                    argListItemMax = mapOf("tags" to 20),
                    argListMaxSize = mapOf("tags" to 20),
                    allowPathLikeArgs = setOf("content"),
                    requiredArgs = listOf("noteId"),
                    validateArgs = { args ->
                        when {
                            args.text("noteId").isNullOrBlank() -> "update_note 缺少 noteId"
                            args.title != null && args.title.isBlank() -> "title 不能为空"
                            args.title == null && args.text("content") == null && args.tags == null ->
                                "update_note 至少需要 title / content / tags 之一"
                            else -> null
                        }
                    },
                    auditExcludedArgs = setOf("content"),
                    resolveTargets = { args, service -> resolveNoteTargets(listOfNotNull(args.text("noteId")), service) },
                    confirmSummary = { args, targets -> summarizeUpdateNote(args, targets) },
                    execute = { args, service -> executeUpdateNote(args, service) }
                ),
                ToolSpec(
                    name = TOOL_DELETE_NOTE,
                    description = "把笔记移入回收站（写操作，必须用户确认后执行，可恢复）",
                    domain = ToolDomain.NOTE,
                    keywords = listOf("删除笔记", "清理笔记", "note"),
                    argSchema = mapOf("noteIds" to ArgType.STRING_LIST),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.HIGH,
                    guide = "- delete_note|noteIds=ID1,ID2 ：把用户指定 ID 的笔记移入回收站（可恢复）",
                    argListItemMax = mapOf("noteIds" to 64),
                    argListMaxSize = mapOf("noteIds" to 50),
                    requiredArgs = listOf("noteIds"),
                    validateArgs = { args ->
                        if (args.items("noteIds").isNullOrEmpty()) "delete_note 缺少 noteIds" else null
                    },
                    resolveTargets = { args, service -> resolveNoteTargets(args.items("noteIds").orEmpty(), service) },
                    confirmSummary = { _, targets ->
                        "把 ${targets.size} 条笔记移入回收站（可恢复）：${formatTargets(targets)}"
                    },
                    execute = { args, service -> executeDeleteNote(args, service) }
                ),
                // ---------------- 文件域（v1.12）：search_files / rename_file / move_file / delete_file ----------------
                ToolSpec(
                    name = TOOL_SEARCH_FILES,
                    description = "按关键词、文件夹或标签检索加密文件（只读；返回文件名、所在文件夹、类型、大小与 AI 摘要）",
                    domain = ToolDomain.FILE,
                    keywords = listOf("文件", "文档", "文件夹", "file"),
                    argSchema = mapOf(
                        "query" to ArgType.STRING,
                        "folder" to ArgType.STRING,
                        "limit" to ArgType.INT
                    ),
                    readOnly = true,
                    needConfirm = false,
                    guide = "- search_files|query=关键词|folder=文件夹 ：查加密文件，query 是文件名、文件夹或文件内容 / AI 摘要标签里的关键词；folder 可省略，写文件夹名只查该文件夹（含子文件夹）",
                    argMaxLengths = mapOf("query" to FileSearch.MAX_QUERY, "folder" to FileSearch.MAX_FOLDER),
                    argIntRanges = mapOf("limit" to 1..50),
                    execute = { args, service -> executeSearchFiles(args, service) }
                ),
                ToolSpec(
                    name = TOOL_RENAME_FILE,
                    description = "给加密文件改名（写操作，必须用户确认后执行）",
                    domain = ToolDomain.FILE,
                    keywords = listOf("改名", "重命名", "文件", "rename"),
                    argSchema = mapOf(
                        "fileId" to ArgType.STRING,
                        "newName" to ArgType.STRING
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.LOW,
                    guide = "- rename_file|fileId=ID|newName=新名字 ：给文件改名，fileId 只能用用户原话或文件卡片里的 ID",
                    argMaxLengths = mapOf("fileId" to 64, "newName" to FileSearch.MAX_NAME),
                    requiredArgs = listOf("fileId", "newName"),
                    validateArgs = { args ->
                        val fileId = args.text("fileId").orEmpty().trim()
                        val newName = args.text("newName").orEmpty()
                        when {
                            fileId.isEmpty() -> "rename_file 缺少 fileId"
                            !ID_PATTERN.matches(fileId) -> "fileId 含非法 ID"
                            newName.isBlank() -> "rename_file 缺少 newName"
                            newName.length > FileSearch.MAX_NAME -> "newName 不能超过 ${FileSearch.MAX_NAME} 字"
                            !FileSearch.isValidName(newName) ->
                                "newName 不能包含 / \\ : * ? \" < > | 等字符"
                            else -> null
                        }
                    },
                    resolveTargets = { args, service ->
                        resolveFileTargets(listOfNotNull(args.text("fileId")), service)
                    },
                    confirmSummary = { args, targets ->
                        val old = targets.firstOrNull()?.label ?: args.text("fileId").orEmpty()
                        "把文件「$old」重命名为「${args.text("newName").orEmpty()}」"
                    },
                    execute = { args, service -> executeRenameFile(args, service) }
                ),
                ToolSpec(
                    name = TOOL_MOVE_FILE,
                    description = "把加密文件移动到指定文件夹（写操作，必须用户确认后执行）",
                    domain = ToolDomain.FILE,
                    keywords = listOf("移动文件", "移到", "文件夹", "move"),
                    argSchema = mapOf(
                        "fileId" to ArgType.STRING,
                        "folder" to ArgType.STRING
                    ),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.MEDIUM,
                    guide = "- move_file|fileId=ID|folder=目标文件夹 ：把文件移到指定文件夹（移到根目录写 根目录），fileId 只能用用户原话或文件卡片里的 ID",
                    argMaxLengths = mapOf("fileId" to 64, "folder" to FileSearch.MAX_FOLDER),
                    requiredArgs = listOf("fileId", "folder"),
                    validateArgs = { args ->
                        val fileId = args.text("fileId").orEmpty().trim()
                        // folder 为 null 表示未提供；空串是 normalizeFolder 归一后的根目录
                        val folder = args.value("folder") as? ArgValue.Text
                        when {
                            fileId.isEmpty() -> "move_file 缺少 fileId"
                            !ID_PATTERN.matches(fileId) -> "fileId 含非法 ID"
                            folder == null -> "move_file 缺少 folder（移到根目录写「根目录」）"
                            folder.value.length > FileSearch.MAX_FOLDER -> "folder 不能超过 ${FileSearch.MAX_FOLDER} 字"
                            else -> null
                        }
                    },
                    resolveTargets = { args, service ->
                        resolveFileTargets(listOfNotNull(args.text("fileId")), service)
                    },
                    confirmSummary = { args, targets ->
                        val label = targets.firstOrNull()?.label ?: args.text("fileId").orEmpty()
                        "把文件「$label」移动到「${FileSearch.folderLabel(args.text("folder").orEmpty())}」"
                    },
                    execute = { args, service -> executeMoveFile(args, service) }
                ),
                ToolSpec(
                    name = TOOL_DELETE_FILE,
                    description = "把加密文件移入回收站（写操作，必须用户确认后执行，可恢复）",
                    domain = ToolDomain.FILE,
                    keywords = listOf("删除文件", "清理文件", "移入回收站", "file"),
                    argSchema = mapOf("fileIds" to ArgType.STRING_LIST),
                    readOnly = false,
                    needConfirm = true,
                    reversible = true,
                    risk = ToolRisk.HIGH,
                    guide = "- delete_file|fileIds=ID1,ID2 ：把用户指定 ID 的文件移入回收站（可恢复）",
                    argListItemMax = mapOf("fileIds" to 64),
                    argListMaxSize = mapOf("fileIds" to 50),
                    requiredArgs = listOf("fileIds"),
                    validateArgs = { args ->
                        val ids = args.items("fileIds").orEmpty()
                        when {
                            ids.isEmpty() -> "delete_file 缺少 fileIds"
                            ids.size > 50 -> "fileIds 一次最多 50 个"
                            ids.any { it.isBlank() || it.length > 64 || !ID_PATTERN.matches(it) } ->
                                "fileIds 含非法 ID"
                            else -> null
                        }
                    },
                    resolveTargets = { args, service ->
                        resolveFileTargets(args.items("fileIds").orEmpty(), service)
                    },
                    confirmSummary = { _, targets ->
                        "把 ${targets.size} 个文件移入回收站（可恢复）：${formatTargets(targets)}"
                    },
                    execute = { args, service -> executeDeleteFile(args, service) }
                ),
                // ---------------- 本地 RAG（v1.13）：ask_vault（只读；混合检索 + 本地模型基于资料回答） ----------------
                ToolSpec(
                    name = TOOL_ASK_VAULT,
                    description = "根据笔记、文件内容、账号备注与照片/视频描述等本地资料回答问题（只读；只依据检索到的资料，不编造）",
                    domain = ToolDomain.RAG,
                    keywords = listOf("资料", "记过", "笔记里", "之前说", "ask", "rag"),
                    argSchema = mapOf(
                        "question" to ArgType.STRING,
                        "limit" to ArgType.INT
                    ),
                    readOnly = true,
                    needConfirm = false,
                    guide = "- ask_vault|question=问题 ：问保险箱里记过的内容（笔记/文件内容/账号备注/照片描述），question 写核心问题",
                    argMaxLengths = mapOf("question" to RagPrompts.MAX_QUESTION),
                    argIntRanges = mapOf("limit" to 1..LocalRag.MAX_LIMIT),
                    requiredArgs = listOf("question"),
                    execute = { args, service -> executeAskVault(args, service, ragAnswerer) }
                ),
                // 以下两个工具只由结果卡/确认卡触发，不在规划阶段暴露给模型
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
                    risk = ToolRisk.LOW,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    argMaxLengths = mapOf("album" to 40),
                    resolveTargets = { args, service -> resolveMediaTargets(args, service) },
                    confirmSummary = { args, targets ->
                        "把 ${targets.size} 个媒体加入相册「${args.album.orEmpty()}」：${formatTargets(targets)}"
                    },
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
                    risk = ToolRisk.HIGH,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    resolveTargets = { args, service -> resolveMediaTargets(args, service) },
                    confirmSummary = { _, targets ->
                        "把 ${targets.size} 个媒体移入回收站（可恢复）：${formatTargets(targets)}"
                    },
                    execute = { args, service -> executeTrash(args, service) }
                ),
                // 由聊天里的图片识别结果触发（不在规划阶段暴露给模型）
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
                    risk = ToolRisk.HIGH,
                    plannerVisible = false,
                    stage = ToolStage.EXECUTE,
                    argMaxLengths = mapOf(
                        "title" to 80, "username" to 120, "password" to 200, "url" to 300,
                        "bankName" to 60, "branchName" to 80, "cardNumber" to 64,
                        "cardHolder" to 60, "realName" to 60, "idNumber" to 40, "note" to 500
                    ),
                    auditExcludedArgs = ActionArgs.SENSITIVE_SUMMARY_ARGS,
                    resolveTargets = { _, _ -> emptyList() },
                    confirmSummary = { args, _ -> summarizeCreateAccount(args) },
                    execute = { args, service -> executeCreateAccount(args, service) }
                )
            )
        )

        /** 媒体类写操作默认的目标解析：按 mediaIds 查询名称，查不到时回退为 ID */
        private suspend fun resolveMediaTargets(args: ActionArgs, service: VaultService): List<ToolTarget> {
            val ids = args.mediaIds.orEmpty()
            val media = runCatching { service.mediaByIds(ids) }.getOrDefault(emptyList())
            val nameById = media.associate { it.id to it.name }
            return ids.map { ToolTarget(it, nameById[it] ?: it) }
        }

        private fun formatTargets(targets: List<ToolTarget>): String = when {
            targets.isEmpty() -> "0 个对象"
            targets.size <= 3 -> targets.joinToString("、") { it.label }
            else -> targets.take(3).joinToString("、") { it.label } + " 等 ${targets.size} 个"
        }

        private fun summarizeUpdateTags(args: ActionArgs, targets: List<ToolTarget>): String = buildString {
            append("为 ${targets.size} 个媒体")
            if (!args.add.isNullOrEmpty()) append("添加标签「${args.add.joinToString("、")}」")
            if (!args.remove.isNullOrEmpty()) {
                if (!args.add.isNullOrEmpty()) append("，")
                append("移除标签「${args.remove.joinToString("、")}」")
            }
            append("：").append(formatTargets(targets))
        }

        /** 笔记类写操作的目标解析：按 noteId / noteIds 查询标题，查不到时回退为 ID */
        private suspend fun resolveNoteTargets(ids: List<String>, service: VaultService): List<ToolTarget> {
            if (ids.isEmpty()) return emptyList()
            val cards = runCatching { service.noteCards(ids) }.getOrDefault(emptyList())
            val titleById = cards.associate { it.id to it.title }
            return ids.map { ToolTarget(it, titleById[it] ?: it) }
        }

        /** 确认卡文案：新建笔记只显示标题与字数/标签，绝不显示正文 */
        private fun summarizeCreateNote(args: ActionArgs): String {
            val content = args.text("content").orEmpty().trim()
            val title = args.title.orEmpty().ifBlank { NoteFulltext.normalizeTitle("", content) }
            val details = buildList {
                if (content.isNotEmpty()) add("约 ${content.length} 字")
                val tags = args.tags.orEmpty()
                if (tags.isNotEmpty()) add("标签：${tags.joinToString("、")}")
            }.joinToString("，")
            val suffix = if (details.isEmpty()) "" else "（$details）"
            return "在「笔记」新建笔记「$title」$suffix"
        }

        /** 确认卡文案：修改笔记只显示标题与将变更的字段，不显示正文内容 */
        private fun summarizeUpdateNote(args: ActionArgs, targets: List<ToolTarget>): String {
            val label = targets.firstOrNull()?.label ?: args.text("noteId").orEmpty()
            val changes = buildList {
                if (args.title != null) add("标题")
                args.text("content")?.let { add("正文（约 ${it.trim().length} 字）") }
                args.tags?.let { add("标签「${it.joinToString("、")}」") }
            }.joinToString("、").ifEmpty { "内容" }
            return "修改笔记「$label」的$changes"
        }

        /** 文件类写操作的目标解析：按 fileId / fileIds 查询文件名，查不到时回退为 ID */
        private suspend fun resolveFileTargets(ids: List<String>, service: VaultService): List<ToolTarget> {
            if (ids.isEmpty()) return emptyList()
            val cards = runCatching { service.fileCards(ids) }.getOrDefault(emptyList())
            val nameById = cards.associate { it.id to it.name }
            return ids.map { ToolTarget(it, nameById[it] ?: it) }
        }

        /** 确认卡文案：只展示类型、标题与「是否填写」，绝不显示密码/完整卡号/完整证件号 */
        private fun summarizeCreateAccount(args: ActionArgs): String {
            val typeLabel = when (args.itemType) {
                "card" -> "银行卡"
                "identity" -> "身份信息"
                "note" -> "其他备注"
                else -> "账号密码"
            }
            val title = args.title.orEmpty().ifBlank { "未命名条目" }
            val details = buildList {
                args.username?.takeIf { it.isNotBlank() }?.let { add("账号：$it") }
                args.password?.takeIf { it.isNotBlank() }?.let { add("密码：已识别（确认后加密保存）") }
                args.url?.takeIf { it.isNotBlank() }?.let { add("网址：$it") }
                args.bankName?.takeIf { it.isNotBlank() }?.let { add("银行：$it") }
                args.branchName?.takeIf { it.isNotBlank() }?.let { add("开户行：$it") }
                args.cardNumber?.takeIf { it.isNotBlank() }?.let { add("卡号尾号：${it.takeLast(4)}") }
                args.cardHolder?.takeIf { it.isNotBlank() }?.let { add("持卡人：$it") }
                args.realName?.takeIf { it.isNotBlank() }?.let { add("姓名：$it") }
                args.idNumber?.takeIf { it.isNotBlank() }?.let { add("证件号：已识别（确认后加密保存）") }
                args.note?.takeIf { it.isNotBlank() }?.let { add("备注：已填写") }
            }.joinToString("；")
            val missingAccount = args.itemType == "password" && args.username.isNullOrBlank()
            val hint = if (missingAccount) "（未确认登录账号，可保存后在条目里补充）" else ""
            return "在「个人信息」新增一条${typeLabel}「$title」" + if (details.isNotEmpty()) "（$details）" else "" + hint
        }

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

        private suspend fun executeSearchNotes(args: ActionArgs, service: VaultService): ToolExecution {
            val query = NoteQuery(
                query = args.query?.trim()?.takeIf { it.isNotEmpty() },
                tag = args.tag?.trim()?.takeIf { it.isNotEmpty() },
                limit = (args.limit ?: 10).coerceIn(1, 50)
            )
            val items = service.searchNotes(query)
            val modelView = buildJsonObject {
                put("tool", TOOL_SEARCH_NOTES)
                put("count", items.size)
                putJsonArray("items") {
                    items.forEach { note ->
                        addJsonObject {
                            put("id", note.id)
                            put("title", note.title)
                            val tags = (note.tags + note.aiTags).filter { it.isNotBlank() }.distinct()
                            if (tags.isNotEmpty()) {
                                putJsonArray("tags") { tags.forEach { add(it) } }
                            }
                            if (note.aiSummary.isNotBlank()) put("summary", note.aiSummary.take(120))
                            if (note.snippet.isNotBlank()) put("snippet", note.snippet.take(80))
                            put("charCount", note.charCount)
                            put("updatedAt", note.updatedAt)
                        }
                    }
                }
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Notes(items, query),
                text = if (items.isEmpty()) {
                    "没有找到匹配的笔记。可以换个关键词，或到「笔记」手动查看。"
                } else {
                    "找到 ${items.size} 条相关笔记，见下方卡片。"
                }
            )
        }

        private suspend fun executeCreateNote(args: ActionArgs, service: VaultService): ToolExecution {
            val card = service.createNote(
                NewNoteRequest(
                    title = args.title.orEmpty().trim(),
                    content = args.text("content").orEmpty(),
                    tags = args.tags.orEmpty()
                )
            )
            val summary = "已保存到「笔记」：${card.title}（已加密）"
            // 模型视图只回传 ID / 标题 / 字数，不回传正文原文
            val modelView = buildJsonObject {
                put("tool", TOOL_CREATE_NOTE)
                put("createdId", card.id)
                put("title", card.title)
                put("charCount", card.content.length)
                put("note", "笔记正文已加密保存，不在模型视图中回传")
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.WriteDone(summary, listOf(card.id), 1),
                text = summary,
                createdId = card.id
            )
        }

        private suspend fun executeUpdateNote(args: ActionArgs, service: VaultService): ToolExecution {
            val id = args.text("noteId").orEmpty()
            val updated = service.updateNote(
                NotePatch(id = id, title = args.title, content = args.text("content"), tags = args.tags)
            )
            val modelView = buildJsonObject {
                put("tool", TOOL_UPDATE_NOTE)
                put("noteId", id)
                put("updated", if (updated != null) 1 else 0)
                if (updated != null) {
                    put("title", updated.title)
                    put("charCount", updated.content.length)
                }
            }.toString()
            if (updated == null) {
                val message = "没有找到要修改的笔记（可能已删除或移入回收站）"
                return ToolExecution(
                    modelView = modelView,
                    card = ResultCardData.WriteDone(message, emptyList(), 0),
                    text = message
                )
            }
            val summary = "已修改笔记「${updated.title}」（已加密）"
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.WriteDone(summary, listOf(updated.id), 1),
                text = summary
            )
        }

        private suspend fun executeDeleteNote(args: ActionArgs, service: VaultService): ToolExecution {
            val ids = args.items("noteIds").orEmpty()
            val result = service.trashNotes(ids)
            val summary = "已把 ${result.changed} 条笔记移入回收站（可恢复）"
            val text = if (result.missingIds.isEmpty()) {
                summary
            } else {
                "$summary（${result.missingIds.size} 条未找到或已删除）"
            }
            return ToolExecution(
                modelView = buildJsonObject {
                    put("tool", TOOL_DELETE_NOTE)
                    put("trashed", result.changed)
                    putJsonArray("missingIds") { result.missingIds.forEach { add(it) } }
                }.toString(),
                card = ResultCardData.WriteDone(summary, ids, result.changed),
                text = text
            )
        }

        private suspend fun executeSearchFiles(args: ActionArgs, service: VaultService): ToolExecution {
            val query = FileQuery(
                query = args.query?.trim()?.takeIf { it.isNotEmpty() },
                folder = args.text("folder")?.trim()?.takeIf { it.isNotEmpty() },
                limit = (args.limit ?: 20).coerceIn(1, 50)
            )
            val items = service.searchFiles(query)
            val modelView = buildJsonObject {
                put("tool", TOOL_SEARCH_FILES)
                put("count", items.size)
                putJsonArray("items") {
                    items.forEach { file ->
                        addJsonObject {
                            put("id", file.id)
                            put("name", file.name)
                            if (file.folder.isNotBlank()) put("folder", file.folder)
                            put("type", FileSearch.typeLabel(file.name, file.mime))
                            put("size", file.size)
                            if (file.tags.isNotEmpty()) {
                                putJsonArray("tags") { file.tags.forEach { add(it) } }
                            }
                            if (file.aiSummary.isNotBlank()) put("summary", file.aiSummary.take(120))
                            put("updatedAt", file.updatedAt)
                        }
                    }
                }
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Files(items, query),
                text = if (items.isEmpty()) {
                    "没有找到匹配的文件。可以换个关键词或文件夹，或到「加密文件」手动查看。"
                } else {
                    "找到 ${items.size} 个匹配的文件，见下方卡片。"
                }
            )
        }

        private suspend fun executeRenameFile(args: ActionArgs, service: VaultService): ToolExecution {
            val id = args.text("fileId").orEmpty()
            val newName = args.text("newName").orEmpty()
            val updated = service.renameFile(id, newName)
            val modelView = buildJsonObject {
                put("tool", TOOL_RENAME_FILE)
                put("fileId", id)
                put("updated", if (updated != null) 1 else 0)
                if (updated != null) put("name", updated.name)
            }.toString()
            if (updated == null) {
                val message = "没有找到要改名的文件（可能已删除或移入回收站）"
                return ToolExecution(
                    modelView = modelView,
                    card = ResultCardData.WriteDone(message, emptyList(), 0),
                    text = message
                )
            }
            val summary = "已把文件重命名为「${updated.name}」（已加密）"
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.WriteDone(summary, listOf(updated.id), 1),
                text = summary
            )
        }

        private suspend fun executeMoveFile(args: ActionArgs, service: VaultService): ToolExecution {
            val id = args.text("fileId").orEmpty()
            val folder = args.text("folder").orEmpty()
            val updated = service.moveFile(id, folder)
            val modelView = buildJsonObject {
                put("tool", TOOL_MOVE_FILE)
                put("fileId", id)
                put("moved", if (updated != null) 1 else 0)
                if (updated != null) {
                    put("name", updated.name)
                    put("folder", if (updated.folder.isBlank()) FileSearch.ROOT_LABEL else updated.folder)
                }
            }.toString()
            if (updated == null) {
                val message = "没有找到要移动的文件（可能已删除或移入回收站）"
                return ToolExecution(
                    modelView = modelView,
                    card = ResultCardData.WriteDone(message, emptyList(), 0),
                    text = message
                )
            }
            val summary = "已把文件「${updated.name}」移动到「${FileSearch.folderLabel(updated.folder)}」（已加密）"
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.WriteDone(summary, listOf(updated.id), 1),
                text = summary
            )
        }

        private suspend fun executeAskVault(
            args: ActionArgs,
            service: VaultService,
            answerer: RagAnswerer?
        ): ToolExecution {
            val question = args.text("question").orEmpty().trim()
            val limit = (args.number("limit") ?: LocalRag.DEFAULT_LIMIT).coerceIn(1, LocalRag.MAX_LIMIT)
            val docs = service.knowledgeDocs()
            if (docs.isEmpty()) {
                return ToolExecution(
                    modelView = buildJsonObject {
                        put("tool", TOOL_ASK_VAULT)
                        put("found", 0)
                        put("reason", "empty_corpus")
                    }.toString(),
                    card = null,
                    text = "保险箱里还没有可用于回答的资料（笔记、文件内容、账号备注或照片/视频描述）。"
                )
            }
            val hits = LocalRag.search(LocalRag.build(docs), question, limit)
            if (hits.isEmpty()) {
                return ToolExecution(
                    modelView = buildJsonObject {
                        put("tool", TOOL_ASK_VAULT)
                        put("found", 0)
                    }.toString(),
                    card = null,
                    text = "没有在笔记、文件内容、账号备注或照片/视频描述里找到相关资料。可以换个说法，或直接到对应入口查看。"
                )
            }
            val generated = answerer?.let { engine ->
                val prompt = RagPrompts.buildAnswerPrompt(question, hits)
                val raw = try {
                    engine.answer(prompt)
                } catch (t: Throwable) {
                    if (t is CancellationException && t !is kotlinx.coroutines.TimeoutCancellationException) throw t
                    null
                }
                raw?.let { RagPrompts.cleanAnswer(it) }?.takeIf { it.isNotEmpty() }
            }
            val answer = generated ?: RagPrompts.fallbackAnswer(hits)
            // 同一个原对象的多个片段在来源卡片里只展示一次（分数最高的在前）
            val sources = hits
                .distinctBy { it.doc.kind to it.doc.refId }
                .map { hit ->
                    RagSource(
                        kind = hit.doc.kind,
                        refId = hit.doc.refId,
                        title = hit.doc.title,
                        snippet = hit.snippet,
                        folder = hit.doc.folder,
                        updatedAt = hit.doc.updatedAt
                    )
                }
            val modelView = buildJsonObject {
                put("tool", TOOL_ASK_VAULT)
                put("found", hits.size)
                put("answered", generated != null)
                putJsonArray("sources") {
                    hits.distinctBy { it.doc.kind to it.doc.refId }.forEach { hit ->
                        addJsonObject {
                            put("kind", hit.doc.kind.label)
                            put("title", hit.doc.title)
                        }
                    }
                }
            }.toString()
            return ToolExecution(
                modelView = modelView,
                card = ResultCardData.Rag(answer = answer, sources = sources),
                text = answer
            )
        }

        private suspend fun executeDeleteFile(args: ActionArgs, service: VaultService): ToolExecution {
            val ids = args.items("fileIds").orEmpty()
            val result = service.trashFiles(ids)
            val summary = "已把 ${result.changed} 个文件移入回收站（可恢复）"
            val text = if (result.missingIds.isEmpty()) {
                summary
            } else {
                "$summary（${result.missingIds.size} 个未找到或已删除）"
            }
            return ToolExecution(
                modelView = buildJsonObject {
                    put("tool", TOOL_DELETE_FILE)
                    put("trashed", result.changed)
                    putJsonArray("missingIds") { result.missingIds.forEach { add(it) } }
                }.toString(),
                card = ResultCardData.WriteDone(summary, ids, result.changed),
                text = text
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
