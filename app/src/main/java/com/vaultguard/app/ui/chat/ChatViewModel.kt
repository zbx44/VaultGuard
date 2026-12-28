package com.vaultguard.app.ui.chat

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vaultguard.app.VaultApplication
import com.vaultguard.app.core.ai.action.ActionArgs
import com.vaultguard.app.core.ai.chat.ChatEngine
import com.vaultguard.app.core.ai.chat.ChatTurn
import com.vaultguard.app.core.ai.chat.ChatTurnKind
import com.vaultguard.app.core.ai.tools.AuditLog
import com.vaultguard.app.core.ai.tools.PendingAction
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.crypto.wipe
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.storage.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 确认卡状态 */
enum class PendingState { NONE, WAITING, CONFIRMED, CANCELLED, EXPIRED }

/** 聊天消息（纯 UI 视图数据；text 永远不包含密码等敏感值，密码只在账号卡字段里展示） */
data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val kind: ChatTurnKind = ChatTurnKind.REPLY,
    val cards: List<ResultCardData> = emptyList(),
    val pending: PendingAction? = null,
    val pendingState: PendingState = PendingState.NONE
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val thinking: Boolean = false,
    /** 正在执行的任务描述（如「正在执行确认的操作…」），null 表示空闲 */
    val taskText: String? = null
)

/**
 * 聊天首屏 ViewModel：
 * - 自然语言 / 快捷指令 → [ChatEngine]（ActionPlanner → ToolExecutor）→ 结果卡 / 确认卡；
 * - 结果卡上的写操作（加相册 / 打标签 / 删除）先产出确认卡，用户点「确认执行」后才真正写入；
 * - 账号卡完整字段（含密码）只从 uiView 交给卡片渲染，聊天文本与 modelView 不含密码。
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as VaultApplication).container
    private val engine: ChatEngine = container.chatEngine
    private val repository: VaultRepository = container.repository
    private val auditLog: AuditLog = container.auditLog

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var nextMessageId = 1L
    private val imageCache = mutableMapOf<String, ImageBitmap>()

    companion object {
        val QUICK_COMMANDS = listOf("找账号", "找照片", "找视频", "整理相册", "最近操作")
    }

    fun onInputChange(value: String) = _uiState.update { it.copy(input = value) }

    /** 锁定时清空聊天记录与图片缓存，避免明文留在内存/界面 */
    fun onLocked() {
        _uiState.value = ChatUiState()
        imageCache.clear()
    }

    fun clearImageCache() = imageCache.clear()

    fun send(rawText: String? = null) {
        val text = (rawText ?: _uiState.value.input).trim()
        if (text.isEmpty() || _uiState.value.thinking) return
        _uiState.update { it.copy(input = "") }
        append(ChatMessage(id = nextId(), fromUser = true, text = text))
        runTask("正在理解你的话…") {
            val turn = engine.handle(text)
            appendTurn(turn)
        }
    }

    /** 快捷指令：绕过模型直接调用工具/读取审计，结果仍走同一套结果卡 */
    fun runQuickCommand(command: String) {
        if (_uiState.value.thinking) return
        append(ChatMessage(id = nextId(), fromUser = true, text = command))
        when (command) {
            "找账号" -> runTask("正在查找账号…") {
                appendTurn(engine.prepareAction("search_accounts", ActionArgs(limit = 20)))
            }
            "找照片" -> runTask("正在查找照片…") {
                appendTurn(engine.prepareAction("search_media", ActionArgs(mediaType = "photo", timeRange = "all", limit = 20)))
            }
            "找视频" -> runTask("正在查找视频…") {
                appendTurn(engine.prepareAction("search_media", ActionArgs(mediaType = "video", timeRange = "all", limit = 20)))
            }
            "整理相册" -> runTask("正在整理相册…") {
                val turn = engine.prepareAction("search_media", ActionArgs(mediaType = "photo", timeRange = "all", limit = 30))
                appendTurn(turn.copy(text = "这里是最近的相册图片。可以点图片上的「相册 / 标签 / 删除」逐项处理，每次都会先给出确认卡。"))
            }
            "最近操作" -> runTask("正在读取最近操作…") {
                val entries = runCatching { auditLog.recent(12) }.getOrDefault(emptyList())
                val time = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                val body = if (entries.isEmpty()) {
                    "还没有操作记录。"
                } else {
                    entries.joinToString("\n") { e ->
                        val who = when (e.actor) {
                            com.vaultguard.app.core.ai.tools.AuditActor.AI -> "AI"
                            com.vaultguard.app.core.ai.tools.AuditActor.MANUAL -> "我"
                            com.vaultguard.app.core.ai.tools.AuditActor.SYSTEM -> "系统"
                        }
                        "${time.format(Date(e.timestamp))} · $who · ${e.tool}/${e.action} · ${e.result}"
                    }
                }
                append(ChatMessage(id = nextId(), fromUser = false, text = "最近操作：\n$body"))
            }
            else -> append(ChatMessage(id = nextId(), fromUser = false, text = "暂不支持这个快捷指令。"))
        }
    }

    fun confirm(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return
        val pending = message.pending ?: return
        if (message.pendingState != PendingState.WAITING || _uiState.value.thinking) return
        runTask("正在执行确认的操作…") {
            val turn = engine.confirm(pending.confirmationId)
            val newState = if (turn.kind == ChatTurnKind.ERROR) PendingState.EXPIRED else PendingState.CONFIRMED
            updateMessage(messageId) { it.copy(pendingState = newState) }
            appendTurn(turn)
        }
    }

    fun cancel(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId } ?: return
        val pending = message.pending ?: return
        if (message.pendingState != PendingState.WAITING || _uiState.value.thinking) return
        runTask("正在取消…") {
            val turn = engine.cancel(pending.confirmationId)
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

    private fun append(message: ChatMessage) = _uiState.update { it.copy(messages = it.messages + message) }

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) = _uiState.update { state ->
        state.copy(messages = state.messages.map { if (it.id == id) transform(it) else it })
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
