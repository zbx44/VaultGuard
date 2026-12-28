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
import com.vaultguard.app.core.ai.ItemExtraction
import com.vaultguard.app.core.ai.ItemExtractionParser
import com.vaultguard.app.core.ai.ItemExtractionPrompts
import com.vaultguard.app.core.ai.aiUnavailableReason
import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.chat.ChatEngine
import com.vaultguard.app.core.ai.chat.ChatTurn
import com.vaultguard.app.core.ai.chat.ChatTurnKind
import com.vaultguard.app.core.ai.chat.StoredChatMessage
import com.vaultguard.app.core.ai.tools.PendingAction
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.media.NoteImageProcessor
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.storage.VaultRepository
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

/** 聊天里选好/拍好、尚未发送的图片（缓存文件为剥离 EXIF 后的 JPEG 临时副本，发送或取消后删除） */
data class ChatAttachment(
    val file: File,
    val preview: ImageBitmap
)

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
    val hasImage: Boolean = false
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
 * 聊天首屏 ViewModel：
 * - 自然语言 / 图片 + 指令 → [ChatEngine]（ActionPlanner → ToolExecutor）→ 结果卡 / 确认卡；
 * - 结果卡上的写操作（加相册 / 打标签 / 删除）先产出确认卡，用户点「确认执行」后才真正写入；
 * - 带图片的消息用本地 LLM 提取银行卡/证件/账号信息，生成「新增个人信息」确认卡，确认后加密保存并把图片存为备注；
 * - 账号卡完整字段（含密码）只从 uiView 交给卡片渲染，聊天文本与 modelView 不含密码；
 * - 对话文本加密保存到 vault/chat.enc.json，锁定时只清内存、不解密显示。
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as VaultApplication).container
    private val engine: ChatEngine = container.chatEngine
    private val repository: VaultRepository = container.repository
    private val localLlm = container.localLlm
    private val aiRuntime get() = container.aiRuntime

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
                        ChatAttachment(file, preview)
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

    fun send(rawText: String? = null) {
        if (_uiState.value.thinking) return
        val text = (rawText ?: _uiState.value.input).trim()
        val attachment = _uiState.value.attachment
        if (text.isEmpty() && attachment == null) return
        _uiState.update { it.copy(input = "", attachment = null) }
        append(
            ChatMessage(
                id = nextId(),
                fromUser = true,
                text = text.ifBlank { "把这个加到个人信息" },
                imagePreview = attachment?.preview,
                hasImage = attachment != null
            )
        )
        if (attachment == null) {
            val blocked = aiUnavailableReply()
            if (blocked != null) {
                append(ChatMessage(id = nextId(), fromUser = false, text = blocked, kind = ChatTurnKind.FALLBACK))
                return
            }
            runTask("正在理解你的话…") {
                val turn = engine.handle(text)
                appendTurn(turn)
            }
        } else {
            val blocked = aiUnavailableReply()
            if (blocked != null) {
                runCatching { attachment.file.delete() }
                append(
                    ChatMessage(
                        id = nextId(),
                        fromUser = false,
                        text = "$blocked（已删除待发送的图片）",
                        kind = ChatTurnKind.ERROR
                    )
                )
                return
            }
            runTask("正在识别图片内容…") {
                handleImageMessage(text, attachment.file)
            }
        }
    }

    /** 图片消息：本地 LLM 提取条目字段 → 生成「新增个人信息」确认卡（确认后才写库） */
    private suspend fun handleImageMessage(text: String, file: File) {
        if (!looksLikeAddRequest(text)) {
            runCatching { file.delete() }
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "已收到图片。带图片的消息目前用于把图片里的信息保存到「个人信息」，可以说“把这个加到个人信息”。",
                    kind = ChatTurnKind.CLARIFY
                )
            )
            return
        }
        val extraction = try {
            val bytes = withContext(Dispatchers.IO) { file.readBytes() }
            try {
                val raw = localLlm.describeImage(bytes, ItemExtractionPrompts.INSTRUCTION, ItemExtractionPrompts.MAX_TOKENS)
                ItemExtractionParser.parse(raw)
            } finally {
                bytes.wipe()
            }
        } catch (t: Throwable) {
            runCatching { file.delete() }
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "图片识别失败：${t.message ?: "未知错误"}",
                    kind = ChatTurnKind.ERROR
                )
            )
            return
        }
        if (!extraction.hasUsefulInfo && extraction.note.isBlank()) {
            runCatching { file.delete() }
            append(
                ChatMessage(
                    id = nextId(),
                    fromUser = false,
                    text = "没能从这张图片里识别出可保存的信息，请换一张更清晰的照片再试。",
                    kind = ChatTurnKind.ERROR
                )
            )
            return
        }
        val turn = engine.prepareAction(ToolRegistry.TOOL_CREATE_ACCOUNT, extraction.toActionArgs())
        val confirmationId = turn.pending?.confirmationId
        if (confirmationId != null) {
            pendingNoteFiles[confirmationId] = file
        } else {
            runCatching { file.delete() }
        }
        appendTurn(turn)
    }

    private fun looksLikeAddRequest(text: String): Boolean {
        if (text.isBlank()) return true
        val keywords = listOf("加", "保存", "录入", "新增", "存", "记", "个人信息", "添加", "收")
        return keywords.any { text.contains(it) }
    }

    private fun ItemExtraction.toActionArgs(): ActionArgs = ActionArgs(
        itemType = when (type) {
            com.vaultguard.app.core.model.ItemType.CARD -> "card"
            com.vaultguard.app.core.model.ItemType.IDENTITY -> "identity"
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
        hasImage = hasImage
    )

    private fun StoredChatMessage.toChatMessage(): ChatMessage = ChatMessage(
        id = id,
        fromUser = fromUser,
        text = text,
        kind = runCatching { ChatTurnKind.valueOf(kind) }.getOrDefault(ChatTurnKind.REPLY),
        timestamp = timestamp.let { if (it > 0) it else System.currentTimeMillis() },
        hasImage = hasImage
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
