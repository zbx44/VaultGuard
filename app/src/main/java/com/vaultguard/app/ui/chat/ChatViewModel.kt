package com.vaultguard.app.ui.chat

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaultguard.app.VaultApplication
import com.vaultguard.app.core.ai.AiTier
import com.vaultguard.app.core.ai.ItemChatIntent
import com.vaultguard.app.core.ai.ItemExtraction
import com.vaultguard.app.core.ai.aiUnavailableReason
import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.chat.ChatEngine
import com.vaultguard.app.core.ai.chat.ChatExchange
import com.vaultguard.app.core.ai.chat.ChatHistoryWindow
import com.vaultguard.app.core.ai.chat.ChatIntentRouter
import com.vaultguard.app.core.ai.chat.ChatLogLine
import com.vaultguard.app.core.ai.chat.ChatTurn
import com.vaultguard.app.core.ai.chat.ChatTurnKind
import com.vaultguard.app.core.ai.chat.FreeChatEngine
import com.vaultguard.app.core.ai.chat.FreeChatLlm
import com.vaultguard.app.core.ai.chat.FreeChatVision
import com.vaultguard.app.core.ai.chat.StoredChatMessage
import com.vaultguard.app.core.ai.tools.PendingAction
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.storage.VaultRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 确认卡状态 */
enum class PendingState { NONE, WAITING, CONFIRMED, CANCELLED, EXPIRED }

/** 聊天附件的来源（v1.17：支持从加密相册选图片、从加密文件选文件进行问答） */
enum class ChatAttachmentKind { LOCAL_IMAGE, VAULT_IMAGE, VAULT_FILE }

/**
 * 聊天输入框上方待发送的附件：
 * - [LOCAL_IMAGE]：拍照 / 系统相册选中的图片（私有缓存中的剥离 EXIF JPEG 临时副本，发送或取消后删除）；
 * - [VAULT_IMAGE]：从加密相册选中的图片（只记 mediaId 与内存预览，不产生明文临时文件，发送时经 VaultService 解密到内存）；
 * - [VAULT_FILE]：从加密文件列表选中的文件（只记 vaultFileId 与文件名，问答时经 VaultService 解密提取正文）。
 */
data class ChatAttachment(
    val kind: ChatAttachmentKind,
    val fileName: String = "",
    val preview: ImageBitmap? = null,
    val file: File? = null,
    val mediaId: String? = null,
    val vaultFileId: String? = null,
    val detail: String = ""
) {
    val isImage: Boolean get() = kind != ChatAttachmentKind.VAULT_FILE

    /** 输入框上方预览条说明文字 */
    val displayLabel: String get() = when (kind) {
        ChatAttachmentKind.LOCAL_IMAGE -> "已选择图片，输入问题后发送（如：这张图里有什么？或“把这个加到个人信息”）"
        ChatAttachmentKind.VAULT_IMAGE ->
            "已选择加密相册图片${if (fileName.isNotBlank()) "「$fileName」" else ""}，输入问题后发送"
        ChatAttachmentKind.VAULT_FILE ->
            "已选择加密文件「$fileName」，输入问题后发送（如：总结这个文件的主要内容）"
    }

    /** 写入聊天记录/气泡的简短附件标签（不含图片原图） */
    val storedLabel: String get() = when (kind) {
        ChatAttachmentKind.LOCAL_IMAGE -> "图片"
        ChatAttachmentKind.VAULT_IMAGE -> "加密相册图片" + if (fileName.isNotBlank()) "·$fileName" else ""
        ChatAttachmentKind.VAULT_FILE -> "加密文件·$fileName"
    }
}

/** 聊天消息（纯 UI 视图数据；text 永远不包含密码等敏感值，密码只在账号卡字段里展示） */
data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val kind: ChatTurnKind = ChatTurnKind.REPLY,
    val cards: List<ResultCardData> = emptyList(),
    val pending: PendingAction? = null,
    val pendingState: PendingState = PendingState.NONE,
    val timestamp: Long = System.currentTimeMillis(),
    /** 仅本会话内展示的用户所发图片缩略图（不落盘、不写入历史） */
    val imagePreview: ImageBitmap? = null,
    /** 历史记录里该条消息是否曾带图片 */
    val hasImage: Boolean = false,
    /** 附件来源标签（如「加密文件·预算.xlsx」「加密相册图片·海边.jpg」；空串表示无附件） */
    val attachmentLabel: String = ""
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val thinking: Boolean = false,
    /** 正在执行的任务描述（如「正在执行确认的操作…」），null 表示空闲 */
    val taskText: String? = null,
    /** 输入框上方待发送的图片附件 */
    val attachment: ChatAttachment? = null,
    /** 已保存的聊天记录（最新在后，供历史页展示） */
    val history: List<StoredChatMessage> = emptyList()
)

/**
 * 聊天首屏 ViewModel（v1.17）：
 * - 文本消息先由 [ChatIntentRouter] 判断是否操作保险箱内容：是 → [ChatEngine]（ActionPlanner → ToolExecutor）
 *   产出结果卡 / 确认卡；不是（或模型判 unknown）→ [FreeChatEngine] 携带前 3 次对话直接与本地模型对话；
 * - 附件消息：图片可选系统相册/拍照/加密相册，文件从加密文件列表选择；带图片说“加到个人信息”沿用分步识别确认卡，
 *   其余情况把问题交给本地模型自由回答（文件先经 VaultService 提取正文）；
 * - 结果卡上的写操作（加相册 / 打标签 / 删除）先产出确认卡，用户点「确认执行」后才真正写入；
 * - 账号卡完整字段（含密码）只从 uiView 交给卡片渲染，聊天文本与 modelView 不含密码；
 * - 对话文本加密保存到 vault/chat.enc.json，锁定时只清内存、不解密显示。
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as VaultApplication).container
    private val engine: ChatEngine = container.chatEngine
    private val repository: VaultRepository = container.repository
    private val vaultService = container.vaultService
    private val localLlm = container.localLlm
    private val itemExtractor = container.itemExtractor
    private val aiRuntime get() = container.aiRuntime
    private val freeChat = FreeChatEngine(
        llm = FreeChatLlm { prompt, maxTokens -> localLlm.generateText(prompt, maxTokens) },
        vision = FreeChatVision { jpeg, question, maxTokens -> localLlm.describeImage(jpeg, question, maxTokens) }
    )

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var nextMessageId = 1L
    private var historyLoaded = false
    private val imageCache = mutableMapOf<String, ImageBitmap>()
    private val persistMutex = Mutex()

    /** 图片消息生成的确认卡 ID → 待保存为该条目图片备注的临时文件 */
    private val pendingNoteFiles = mutableMapOf<String, File>()

    companion object {
        private const val ATTACH_DIR = "chat-attach"
        private const val CAMERA_DIR = "note-camera"
        private const val MAX_HISTORY = 400
    }

    fun onInputChange(value: String) = _uiState.update { it.copy(input = value) }

    /** 解锁后加载已加密保存的聊天记录（只加载一次） */
    fun onUnlocked() {
        if (historyLoaded) return
        historyLoaded = true
        viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) {
                runCatching { repository.readChatHistory() }.getOrDefault(emptyList())
            }
            if (stored.isEmpty()) return@launch
            val loaded = stored.map { it.toChatMessage() }
            nextMessageId = maxOf(nextMessageId, (loaded.maxOfOrNull { it.id } ?: 0L) + 1)
            _uiState.update { state ->
                if (state.messages.isEmpty()) {
                    state.copy(messages = loaded, history = stored)
                } else state
            }
        }
    }

    /** 锁定时清空聊天记录与图片缓存，避免明文留在内存/界面，并删除未发送/待确认的临时图片 */
    fun onLocked() {
        val attach = _uiState.value.attachment
        _uiState.value = ChatUiState()
        imageCache.clear()
        historyLoaded = false
        pendingNoteFiles.values.forEach { runCatching { it.delete() } }
        pendingNoteFiles.clear()
        runCatching { attach?.file?.delete() }
        runCatching {
            File(getApplication<Application>().cacheDir, ATTACH_DIR).listFiles()?.forEach { it.delete() }
        }
    }

    fun clearImageCache() = imageCache.clear()

    /** 本地 AI 预算不可用时返回规则兜底提示；可用时返回 null */
    private fun aiUnavailableReply(): String? {
        if (aiRuntime.budget.available) return null
        val reason = aiUnavailableReason(aiRuntime.profile, localLlm.status().installed, false) ?: "性能自检未通过"
        return "本地 AI 当前不可用：$reason。已切换为规则兜底，请使用下方入口手动查找，或到「设置 → 本地 AI 性能自检」重新检测。"
    }

    /** 选择/拍摄了一张图片：剥离 EXIF 并按 2048 压缩后复制到私有缓存，生成预览等待发送 */
    fun attachImage(uri: Uri, tempSource: File?) {
        if (_uiState.value.thinking) return
        aiUnavailableReply()?.let { message ->
            runCatching { tempSource?.delete() }
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "$message（无法识别图片）",
                    kind = ChatTurnKind.ERROR
                )
            )
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val prepared = NoteImageProcessor.prepare(app, uri) ?: error("无法读取所选图片")
                    val bytes = prepared.bytes
                    try {
                        val dir = File(app.cacheDir, ATTACH_DIR).apply { mkdirs() }
                        val file = File(dir, "att-${UUID.randomUUID()}.jpg")
                        FileOutputStream(file).use { it.write(bytes) }
                        val preview = decodePreview(bytes) ?: error("图片解码失败")
                        ChatAttachment(
                            kind = ChatAttachmentKind.LOCAL_IMAGE,
                            fileName = "图片",
                            preview = preview,
                            file = file
                        )
                    } finally {
                        bytes.wipe()
                        tempSource?.let { runCatching { it.delete() } }
                    }
                }
            }
            outcome.onSuccess { attachment ->
                val previous = _uiState.value.attachment?.file
                _uiState.update { it.copy(attachment = attachment) }
                previous?.let { runCatching { it.delete() } }
            }.onFailure { t ->
                runCatching { tempSource?.delete() }
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = "图片添加失败：${t.message ?: "未知错误"}",
                        kind = ChatTurnKind.ERROR
                    )
                )
            }
        }
    }

    fun clearAttachment() {
        val file = _uiState.value.attachment?.file
        _uiState.update { it.copy(attachment = null) }
        file?.let { runCatching { it.delete() } }
    }

    /** 从加密相册选择了一张图片（v1.17）：只保存 mediaId 与内存缩略图，发送时经 VaultService 解密到内存 */
    fun attachVaultImage(mediaId: String) {
        if (_uiState.value.thinking) return
        aiUnavailableReply()?.let { message ->
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "$message（无法选择加密相册图片）",
                    kind = ChatTurnKind.ERROR
                )
            )
            return
        }
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val entry = repository.mediaByIds(listOf(mediaId))
                        .firstOrNull { !it.isTrashed && !it.isVideo && !it.isNoteImage }
                        ?: error("图片不存在或已被移入回收站")
                    val bytes = vaultService.mediaImageBytes(mediaId) ?: error("无法读取所选图片")
                    try {
                        val preview = decodePreview(bytes) ?: error("图片解码失败")
                        ChatAttachment(
                            kind = ChatAttachmentKind.VAULT_IMAGE,
                            fileName = entry.name,
                            preview = preview,
                            mediaId = mediaId
                        )
                    } finally {
                        bytes.wipe()
                    }
                }
            }
            outcome.onSuccess { attachment ->
                val previous = _uiState.value.attachment?.file
                _uiState.update { it.copy(attachment = attachment) }
                previous?.let { runCatching { it.delete() } }
            }.onFailure { t ->
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = "选择加密相册图片失败：${t.message ?: "未知错误"}",
                        kind = ChatTurnKind.ERROR
                    )
                )
            }
        }
    }

    /** 从加密文件列表选择了一个文件（v1.17）：只记录文件 ID 与名称，问答时再按需解密提取正文 */
    fun attachVaultFile(fileId: String) {
        if (_uiState.value.thinking) return
        aiUnavailableReply()?.let { message ->
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "$message（无法选择加密文件）",
                    kind = ChatTurnKind.ERROR
                )
            )
            return
        }
        viewModelScope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val card = vaultService.fileCards(listOf(fileId)).firstOrNull()
                        ?: error("文件不存在或已被移入回收站")
                    ChatAttachment(
                        kind = ChatAttachmentKind.VAULT_FILE,
                        fileName = card.name,
                        vaultFileId = fileId,
                        detail = if (card.folder.isBlank()) "根目录" else card.folder
                    )
                }
            }
            outcome.onSuccess { attachment ->
                val previous = _uiState.value.attachment?.file
                _uiState.update { it.copy(attachment = attachment) }
                previous?.let { runCatching { it.delete() } }
            }.onFailure { t ->
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = "选择加密文件失败：${t.message ?: "未知错误"}",
                        kind = ChatTurnKind.ERROR
                    )
                )
            }
        }
    }

    /** 加密相册图片列表（聊天「从加密相册选择」用） */
    suspend fun loadVaultImages(): List<MediaEntry> = withContext(Dispatchers.IO) {
        runCatching { repository.mediaEntries() }.getOrDefault(emptyList())
    }

    /** 加密相册图片缩略图（解密到内存并缓存，锁定清空） */
    suspend fun loadVaultImageThumb(id: String): ImageBitmap? = loadPhoto(id, thumbnail = true)

    /** 加密文件列表（聊天「从加密文件选择」用） */
    suspend fun loadVaultFiles(): List<FileMeta> = withContext(Dispatchers.IO) {
        runCatching { repository.fileMetas() }.getOrDefault(emptyList())
    }

    fun send(rawText: String? = null) {
        if (_uiState.value.thinking) return
        val typed = (rawText ?: _uiState.value.input).trim()
        val attachment = _uiState.value.attachment
        if (typed.isEmpty() && attachment == null) return
        // 空白输入时按附件类型给默认提示语：加密图片/文件默认问答，系统相册/拍照图片保持「加到个人信息」
        val text = typed.ifBlank {
            when (attachment?.kind) {
                ChatAttachmentKind.VAULT_FILE -> "请总结这个文件的主要内容"
                ChatAttachmentKind.VAULT_IMAGE -> "请描述这张图片"
                else -> "把这个加到个人信息"
            }
        }
        _uiState.update { it.copy(input = "", attachment = null) }
        append(
            ChatMessage(
                id = nextId(),
                fromUser = true,
                text = text,
                imagePreview = attachment?.preview,
                hasImage = attachment?.isImage == true,
                attachmentLabel = attachment?.storedLabel.orEmpty()
            )
        )
        val blocked = aiUnavailableReply()
        if (blocked != null) {
            runCatching { attachment?.file?.delete() }
            val suffix = when {
                attachment == null -> ""
                attachment.isImage -> "（已删除待发送的图片）"
                else -> "（已取消待发送的文件）"
            }
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = blocked + suffix,
                    kind = if (attachment == null) ChatTurnKind.FALLBACK else ChatTurnKind.ERROR
                )
            )
            return
        }
        when {
            attachment == null -> {
                val vaultOp = ChatIntentRouter.isVaultOperation(text)
                runTask(if (vaultOp) "正在理解你的话…" else "正在思考…") {
                    appendTurn(handleTextMessage(text))
                }
            }
            attachment.isImage -> {
                val addToPersonal = ItemChatIntent.isAddToPersonalInfo(text)
                runTask(if (addToPersonal) "正在识别图片内容…" else "正在分析图片…") {
                    appendTurn(handleImageAttachment(text, attachment, addToPersonal))
                }
            }
            else -> {
                runTask("正在读取文件内容…") {
                    appendTurn(handleFileAttachment(text, attachment))
                }
            }
        }
    }

    /**
     * 文本消息（v1.17）：
     * 1. 规则判断是否为操作保险箱内容（查找/增加/删除/更新个人信息、相册、文件、视频、笔记等）；
     * 2. 是 → 现有 [ChatEngine] 逻辑（结果卡 / 确认卡 / 追问）；模型明确判 unknown 时转自由对话；
     * 3. 不是 → 携带前 3 次对话交给本地大模型自由回答。
     */
    private suspend fun handleTextMessage(text: String): ChatTurn {
        if (!ChatIntentRouter.isVaultOperation(text)) return freeChatReply(text)
        val turn = engine.handle(text)
        if (turn.kind == ChatTurnKind.CLARIFY && turn.unknownIntent) return freeChatReply(text)
        return turn
    }

    /** 直接与本地大模型对话：提示词 + 前 3 次对话内容交给模型，由其自由输出 */
    private suspend fun freeChatReply(text: String): ChatTurn {
        val history = recentExchanges()
        return try {
            val reply = freeChat.reply(text, history, freeChatMaxTokens())
            if (reply.isBlank()) {
                ChatTurn("模型没有返回内容，请换个说法再试。", kind = ChatTurnKind.ERROR)
            } else {
                ChatTurn(reply, kind = ChatTurnKind.REPLY)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            ChatTurn("回答生成失败：${t.message ?: "未知错误"}", kind = ChatTurnKind.ERROR)
        }
    }

    /** 最近的对话轮次（仅本会话/已加载的聊天消息；当前这条用户消息尚未有回复，不会被计入） */
    private fun recentExchanges(): List<ChatExchange> = ChatHistoryWindow.recentExchanges(
        _uiState.value.messages.map { message ->
            ChatLogLine(
                fromUser = message.fromUser,
                text = message.text,
                isReply = message.kind == ChatTurnKind.REPLY
            )
        }
    )

    /** 自由对话/问答的生成长度按本地 AI 自检档位限幅（比一行指令需要更长的输出空间） */
    private fun freeChatMaxTokens(): Int = when (aiRuntime.budget.tier) {
        AiTier.HIGH -> 320
        AiTier.MEDIUM -> 256
        AiTier.LOW -> 192
        else -> FreeChatEngine.DEFAULT_MAX_TOKENS
    }

    /**
     * 图片附件消息（v1.17）：
     * - 文本是「加到个人信息」→ 沿用 [ItemExtractor] 分步识别 → 确认卡（确认后才写库，并把图片存为备注）；
     * - 其他任意问题 → 不限制问题内容与提示词，直接把问题交给本地多模态模型自由回答。
     */
    private suspend fun handleImageAttachment(
        text: String,
        attachment: ChatAttachment,
        addToPersonal: Boolean
    ): ChatTurn {
        val bytes = readAttachmentImageBytes(attachment)
            ?: return ChatTurn("无法读取所选图片（可能已被删除或移入回收站）。", kind = ChatTurnKind.ERROR)
        if (!addToPersonal) {
            return try {
                val reply = freeChat.answerImage(bytes, text, freeChatMaxTokens())
                runCatching { attachment.file?.delete() }
                if (reply.isBlank()) {
                    ChatTurn("模型没有返回内容，请换个说法再试。", kind = ChatTurnKind.ERROR)
                } else {
                    ChatTurn(reply, kind = ChatTurnKind.REPLY)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                ChatTurn("回答生成失败：${t.message ?: "未知错误"}", kind = ChatTurnKind.ERROR)
            } finally {
                bytes.wipe()
            }
        }
        // 本地临时图片文件直接作为条目图片备注；加密相册图片需要先写到私有缓存副本（不落公共目录，确认/失败后删除）
        val noteFile = try {
            attachment.file ?: withContext(Dispatchers.IO) {
                val dir = File(getApplication<Application>().cacheDir, ATTACH_DIR).apply { mkdirs() }
                val file = File(dir, "att-${UUID.randomUUID()}.jpg")
                FileOutputStream(file).use { it.write(bytes) }
                file
            }
        } catch (c: CancellationException) {
            bytes.wipe()
            throw c
        } catch (t: Throwable) {
            bytes.wipe()
            runCatching { attachment.file?.delete() }
            return ChatTurn("图片保存失败：${t.message ?: "未知错误"}", kind = ChatTurnKind.ERROR)
        }
        val extraction = try {
            itemExtractor.extract(bytes)
        } catch (t: Throwable) {
            if (t is CancellationException && t !is kotlinx.coroutines.TimeoutCancellationException) throw t
            runCatching { noteFile.delete() }
            return ChatTurn("图片识别失败：${t.message ?: "未知错误"}", kind = ChatTurnKind.ERROR)
        } finally {
            bytes.wipe()
        }
        if (!extraction.hasUsefulInfo && extraction.note.isBlank()) {
            runCatching { noteFile.delete() }
            return ChatTurn("没能从这张图片里识别出可保存的信息，请换一张更清晰的照片再试。", kind = ChatTurnKind.ERROR)
        }
        val turn = engine.prepareAction(ToolRegistry.TOOL_CREATE_ACCOUNT, extraction.toActionArgs())
        val confirmationId = turn.pending?.confirmationId
        if (confirmationId != null) {
            pendingNoteFiles[confirmationId] = noteFile
        } else {
            runCatching { noteFile.delete() }
        }
        return turn
    }

    /** 读取图片附件的明文字节（本地临时文件或经 VaultService 解密的加密相册图片） */
    private suspend fun readAttachmentImageBytes(attachment: ChatAttachment): ByteArray? =
        withContext(Dispatchers.IO) {
            when (attachment.kind) {
                ChatAttachmentKind.LOCAL_IMAGE ->
                    runCatching { attachment.file?.takeIf { it.isFile }?.readBytes() }.getOrNull()
                ChatAttachmentKind.VAULT_IMAGE ->
                    attachment.mediaId?.let { id ->
                        runCatching { vaultService.mediaImageBytes(id) }.getOrNull()
                    }
                ChatAttachmentKind.VAULT_FILE -> null
            }
        }

    /**
     * 文件附件消息（v1.17）：经 VaultService 提取加密文件正文（txt/md/html/docx/xlsx/pptx），
     * 把文件名 + 正文 + 用户问题交给本地大模型自由回答；无法提取文字的文件提示改用其他应用打开。
     */
    private suspend fun handleFileAttachment(text: String, attachment: ChatAttachment): ChatTurn {
        val fileId = attachment.vaultFileId
            ?: return ChatTurn("没有选择文件。", kind = ChatTurnKind.ERROR)
        val content = try {
            vaultService.fileText(fileId)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
        if (content == null) {
            return ChatTurn("文件不存在或已被移入回收站。", kind = ChatTurnKind.ERROR)
        }
        if (!content.readable || content.text.isBlank()) {
            val reason = content.message.ifBlank { "暂时无法提取文字" }
            return ChatTurn(
                "「${content.name}」$reason，暂不支持基于文件内容问答，可下载后用其他应用打开。",
                kind = ChatTurnKind.ERROR
            )
        }
        return try {
            val reply = freeChat.answerFile(content.name, content.text, text, freeChatMaxTokens())
            if (reply.isBlank()) {
                ChatTurn("模型没有返回内容，请换个说法再试。", kind = ChatTurnKind.ERROR)
            } else {
                ChatTurn(reply, kind = ChatTurnKind.REPLY)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            ChatTurn("回答生成失败：${t.message ?: "未知错误"}", kind = ChatTurnKind.ERROR)
        }
    }

    private fun ItemExtraction.toActionArgs(): ActionArgs = ActionArgs(
        itemType = when (type) {
            com.vaultguard.app.core.model.ItemType.CARD -> "card"
            com.vaultguard.app.core.model.ItemType.IDENTITY -> "identity"
            com.vaultguard.app.core.model.ItemType.CUSTOM -> "note"
            else -> "password"
        },
        title = suggestedTitle(),
        username = username.takeIf { it.isNotBlank() },
        password = password.takeIf { it.isNotBlank() },
        url = url.takeIf { it.isNotBlank() },
        bankName = bankName.takeIf { it.isNotBlank() },
        branchName = branchName.takeIf { it.isNotBlank() },
        cardNumber = cardNumber.takeIf { it.isNotBlank() },
        cardHolder = cardHolder.takeIf { it.isNotBlank() },
        realName = realName.takeIf { it.isNotBlank() },
        idNumber = idNumber.takeIf { it.isNotBlank() },
        note = note.takeIf { it.isNotBlank() }
    )

    fun confirm(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return
        val pending = message.pending ?: return
        if (message.pendingState != PendingState.WAITING || _uiState.value.thinking) return
        runTask("正在执行确认的操作…") {
            val turn = engine.confirm(pending.confirmationId)
            val newState = if (turn.kind == ChatTurnKind.ERROR) PendingState.EXPIRED else PendingState.CONFIRMED
            updateMessage(messageId) { it.copy(pendingState = newState) }
            val noteFile = pendingNoteFiles.remove(pending.confirmationId)
            if (turn.kind != ChatTurnKind.ERROR && noteFile != null) {
                val createdId = turn.createdId
                if (createdId != null) {
                    val error = attachNoteImage(createdId, noteFile)
                    runCatching { noteFile.delete() }
                    appendTurn(turn)
                    append(
                        ChatMessage(
                            id = nextId(),
                            fromUser = false,
                            text = if (error == null) "已把这张图片一并保存为该条目的图片备注。" else "条目已保存，但图片备注保存失败：$error",
                            kind = if (error == null) ChatTurnKind.REPLY else ChatTurnKind.ERROR
                        )
                    )
                } else {
                    runCatching { noteFile.delete() }
                    appendTurn(turn)
                }
            } else {
                runCatching { noteFile?.delete() }
                appendTurn(turn)
            }
        }
    }

    fun cancel(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return
        val pending = message.pending ?: return
        if (message.pendingState != PendingState.WAITING || _uiState.value.thinking) return
        runTask("正在取消…") {
            val turn = engine.cancel(pending.confirmationId)
            pendingNoteFiles.remove(pending.confirmationId)?.let { runCatching { it.delete() } }
            updateMessage(messageId) { it.copy(pendingState = PendingState.CANCELLED) }
            appendTurn(turn)
        }
    }

    /** 结果卡上的写操作：只生成确认卡，不直接执行 */
    fun prepareMediaAction(tool: String, mediaIds: List<String>, album: String? = null, tags: List<String>? = null) {
        if (mediaIds.isEmpty() || _uiState.value.thinking) return
        val args = when (tool) {
            "add_to_album" -> ActionArgs(mediaIds = mediaIds, album = album)
            "update_tags" -> ActionArgs(mediaIds = mediaIds, add = tags)
            "trash_media" -> ActionArgs(mediaIds = mediaIds)
            else -> return
        }
        runTask("正在生成确认卡…") {
            appendTurn(engine.prepareAction(tool, args))
        }
    }

    /** 清空已保存的聊天记录（历史页调用） */
    fun clearHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { repository.clearChatHistory() } }
            pendingNoteFiles.values.forEach { runCatching { it.delete() } }
            pendingNoteFiles.clear()
            _uiState.update { it.copy(messages = emptyList(), history = emptyList()) }
        }
    }

    private suspend fun attachNoteImage(itemId: String, file: File): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        runCatching {
            val item = repository.findItem(itemId) ?: error("条目不存在")
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
            repository.saveItemWithNoteImages(app, item, listOf(uri), emptyList())
        }.exceptionOrNull()?.message
    }

    private fun runTask(label: String, block: suspend () -> Unit) {
        if (_uiState.value.thinking) return
        _uiState.update { it.copy(thinking = true, taskText = label) }
        viewModelScope.launch {
            val outcome = runCatching { block() }
            _uiState.update { it.copy(thinking = false, taskText = null) }
            outcome.onFailure { t ->
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = t.message ?: "操作失败，请稍后重试。",
                        kind = ChatTurnKind.ERROR
                    )
                )
            }
        }
    }

    private fun appendTurn(turn: ChatTurn) {
        when (turn.kind) {
            ChatTurnKind.CLARIFY, ChatTurnKind.FALLBACK -> {
                append(ChatMessage(id = nextId(), fromUser = false, text = turn.text, kind = turn.kind))
            }
            ChatTurnKind.CONFIRM -> {
                val pending = turn.pending
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = turn.text,
                        kind = turn.kind,
                        pending = pending,
                        pendingState = if (pending != null) PendingState.WAITING else PendingState.NONE
                    )
                )
            }
            else -> {
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = turn.text,
                        kind = turn.kind,
                        cards = turn.cards
                    )
                )
            }
        }
    }

    private fun nextId(): Long = nextMessageId++

    private fun append(message: ChatMessage) {
        val persist = message.kind != ChatTurnKind.CONFIRM && message.text.isNotBlank()
        val stored = if (persist) message.toStored() else null
        _uiState.update { state ->
            state.copy(
                messages = state.messages + message,
                history = if (stored != null) (state.history + stored).takeLast(MAX_HISTORY) else state.history
            )
        }
        if (stored != null) {
            viewModelScope.launch {
                persistMutex.withLock {
                    withContext(Dispatchers.IO) { runCatching { repository.appendChatHistory(stored) } }
                }
            }
        }
    }

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) = _uiState.update { state ->
        state.copy(messages = state.messages.map { if (it.id == id) transform(it) else it })
    }

    private fun ChatMessage.toStored(): StoredChatMessage = StoredChatMessage(
        id = id,
        fromUser = fromUser,
        text = text,
        kind = kind.name,
        timestamp = timestamp,
        hasImage = hasImage,
        attachmentLabel = attachmentLabel
    )

    private fun StoredChatMessage.toChatMessage(): ChatMessage = ChatMessage(
        id = id,
        fromUser = fromUser,
        text = text,
        kind = runCatching { ChatTurnKind.valueOf(kind) }.getOrDefault(ChatTurnKind.REPLY),
        timestamp = timestamp.let { if (it > 0) it else System.currentTimeMillis() },
        hasImage = hasImage,
        attachmentLabel = attachmentLabel
    )

    private fun decodePreview(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 360) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        return bitmap.asImageBitmap()
    }

    // ---------------- 卡片缩略图（只解密密文到内存，不落盘） ----------------

    suspend fun loadPhoto(id: String, thumbnail: Boolean = true): ImageBitmap? = withContext(Dispatchers.IO) {
        if (thumbnail) imageCache[id]?.let { return@withContext it }
        val bytes = runCatching { repository.readMediaBytes(id) }.getOrNull() ?: return@withContext null
        val bitmap = try {
            if (thumbnail) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 360) sample *= 2
                BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } else {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } finally {
            bytes.wipe()
        }
        val image = bitmap?.asImageBitmap()
        if (image != null && thumbnail) imageCache[id] = image
        image
    }

    suspend fun loadVideoThumb(id: String): ImageBitmap? = withContext(Dispatchers.IO) {
        imageCache[id]?.let { return@withContext it }
        val bytes = runCatching { repository.readMediaThumb(id) }.getOrNull() ?: return@withContext null
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            bytes.wipe()
        }
        val image = bitmap?.asImageBitmap()
        if (image != null) imageCache[id] = image
        image
    }

    /** 聊天卡片打开媒体：从当前媒体列表解析真实条目（回收站/已删除的不打开） */
    suspend fun resolveMedia(id: String): MediaEntry? = withContext(Dispatchers.IO) {
        runCatching { repository.mediaByIds(listOf(id)).firstOrNull() }.getOrNull()
    }
}
