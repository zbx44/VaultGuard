package com.vaultguard.app.ui.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddAPhoto
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Label
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.io.File
import java.util.UUID
import com.vaultguard.app.BuildConfig
import com.vaultguard.app.core.ai.chat.ChatTurnKind
import com.vaultguard.app.core.ai.tools.AccountCard
import com.vaultguard.app.core.ai.tools.FileSummary
import com.vaultguard.app.core.ai.tools.MediaSummary
import com.vaultguard.app.core.ai.tools.NoteSummary
import com.vaultguard.app.core.ai.tools.PendingAction
import com.vaultguard.app.core.ai.tools.RagSource
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.ai.video.VideoIndexStatus
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.MediaSource
import com.vaultguard.app.core.rag.KnowledgeKind
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.common.PillBadge
import com.vaultguard.app.ui.media.formatBytes
import com.vaultguard.app.ui.media.formatDuration
import com.vaultguard.app.ui.notes.formatNoteTime

/**
 * 聊天首屏：消息流 + 输入框 + 快捷指令 + 结果卡片（账号/媒体/确认/任务状态）。
 * 顶栏与锁屏仍由 VaultApp 提供；本页只负责内容区。
 */
@Composable
fun ChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onAttachImage: (Uri, File?) -> Unit,
    onClearAttachment: () -> Unit,
    onOpenPhotoPicker: () -> Unit,
    onOpenVaultImagePicker: () -> Unit,
    onOpenVaultFilePicker: () -> Unit,
    onOpenHistory: () -> Unit,
    onConfirm: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onMediaAction: (tool: String, ids: List<String>, album: String?, tags: List<String>?) -> Unit,
    onCopy: (String, String) -> Unit,
    loadPhoto: suspend (String, Boolean) -> ImageBitmap?,
    loadVideoThumb: suspend (String) -> ImageBitmap?,
    onOpenItem: (String) -> Unit,
    onOpenMedia: (MediaSummary, Long) -> Unit,
    onOpenItems: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenNote: (String) -> Unit,
    onOpenFiles: () -> Unit,
    onOpenFile: (FileSummary) -> Unit,
    onOpenMediaGallery: () -> Unit,
    onOpenVideos: () -> Unit,
    onOpenTrash: () -> Unit,
    aiAvailable: Boolean = true,
    aiUnavailableReason: String? = null
) {
    val listState = rememberLazyListState()
    val context = LocalContext.current
    var albumTarget by remember { mutableStateOf<List<String>?>(null) }
    var tagTarget by remember { mutableStateOf<List<String>?>(null) }
    var albumInput by remember { mutableStateOf("") }
    var tagInput by remember { mutableStateOf("") }
    var cameraFile by remember { mutableStateOf<File?>(null) }
    var attachMenu by remember { mutableStateOf(false) }
    val externalNotifier = LocalExternalLaunchNotifier.current
    // 思考期间发送键已置灰；键盘「发送」动作仍会回调 onSend，这里给出明确提示而不是静默丢弃输入
    val sendWithBusyHint: () -> Unit = {
        if (state.thinking) {
            Toast.makeText(context, "回答中，请稍候…", Toast.LENGTH_SHORT).show()
        } else {
            onSend()
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = cameraFile
        cameraFile = null
        if (ok && file != null && file.length() > 0L) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            onAttachImage(uri, file)
        } else {
            file?.let { runCatching { it.delete() } }
        }
    }
    DisposableEffect(Unit) {
        onDispose { cameraFile?.let { runCatching { it.delete() } } }
    }

    LaunchedEffect(state.messages.size, state.thinking) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) runCatching { listState.animateScrollToItem(count - 1) }
    }

    Column(Modifier.fillMaxSize()) {
        // 品牌标题区（主页顶栏不显示标题，由内容区承担）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconTile(
                icon = Icons.Rounded.Lock,
                size = 36.dp,
                iconSize = 18.dp,
                container = MaterialTheme.colorScheme.primaryContainer,
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "私语",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "本地私有加密资产 · AI 助手 · v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onOpenHistory) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = "聊天记录",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            PillBadge(
                text = if (aiAvailable) "离线运行" else "AI 不可用",
                container = if (aiAvailable) {
                    MaterialTheme.colorScheme.surfaceVariant
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
                content = if (aiAvailable) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                }
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 14.dp, end = 14.dp, top = 8.dp, bottom = 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!aiAvailable) {
                item(key = "ai_unavailable") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "本地 AI 当前不可用",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "原因：${aiUnavailableReason ?: "性能自检未通过"}。" +
                                    "已切换为规则兜底，AI 对话与图片识别入口已关闭；请使用下方入口手动查找，" +
                                    "或到「设置 → 本地 AI 性能自检」重新检测。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
            if (state.messages.isEmpty()) {
                item(key = "welcome") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "你好，我是私语的本地 AI 助手",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "你可以直接和我聊天，也可以让我找账号、找笔记、找文件、找照片/视频、记笔记、识别照片并保存为个人信息条目，" +
                                    "或者点输入框左侧「+」从加密相册选图片、从加密文件选文件，就图片或文件内容直接向我提问。" +
                                    "操作保险箱内容的请求按原有流程处理，涉及修改都会先给出确认卡；其他问题由本地模型直接回答（会参考前 3 次对话）。" +
                                    "密码等敏感内容只在账号卡里展示，不会出现在聊天文字中。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            items(state.messages, key = { it.id }) { message ->
                MessageItem(
                    message = message,
                    loadPhoto = loadPhoto,
                    loadVideoThumb = loadVideoThumb,
                    onConfirm = onConfirm,
                    onCancel = onCancel,
                    onCopy = onCopy,
                    onOpenItem = onOpenItem,
                    onOpenMedia = onOpenMedia,
                    onOpenMediaGallery = onOpenMediaGallery,
                    onOpenVideos = onOpenVideos,
                    onOpenItems = onOpenItems,
                    onOpenNotes = onOpenNotes,
                    onOpenNote = onOpenNote,
                    onOpenFiles = onOpenFiles,
                    onOpenFile = onOpenFile,
                    onOpenTrash = onOpenTrash,
                    onPickAlbum = { ids -> albumInput = ""; albumTarget = ids },
                    onPickTag = { ids -> tagInput = ""; tagTarget = ids },
                    onTrash = { ids -> onMediaAction("trash_media", ids, null, null) }
                )
            }
            if (state.thinking) {
                item(key = "thinking") {
                    ThinkingBubble(state.taskText ?: "正在思考…")
                }
            }
        }

        // 人工兜底入口（保留现有条目/相册/视频/回收站页，与 AI 共用同一套存储）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            EntryChip("个人信息", Icons.Rounded.AccountCircle, onOpenItems)
            EntryChip("笔记", Icons.Rounded.Description, onOpenNotes)
            EntryChip("文件", Icons.Rounded.InsertDriveFile, onOpenFiles)
            EntryChip("加密相册", Icons.Rounded.Image, onOpenMediaGallery)
            EntryChip("加密视频", Icons.Rounded.Movie, onOpenVideos)
            EntryChip("回收站", Icons.Rounded.Delete, onOpenTrash)
        }

        if (aiAvailable) {
        // 已选附件预览（发送前可移除）：本地/加密相册图片显示缩略图，加密文件显示文件图标与名称
        state.attachment?.let { attachment ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val preview = attachment.preview
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = "待发送的图片",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    IconTile(
                        icon = if (attachment.isImage) Icons.Rounded.Image else Icons.Rounded.InsertDriveFile,
                        size = 52.dp,
                        iconSize = 24.dp,
                        container = MaterialTheme.colorScheme.primaryContainer,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = attachment.displayLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (attachment.detail.isNotBlank()) {
                        Text(
                            text = "所在位置：${attachment.detail}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(onClick = onClearAttachment) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "移除附件",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 思考期间在输入框上方给出可见提示（发送键同时置灰）
        if (state.thinking) {
            Text(
                text = "回答中，请稍候…发送键暂时不可用",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 2.dp)
            )
        }

        // 输入框（左侧「+」选择照片/拍照/加密相册图片/加密文件，右侧发送）；本地 AI 不可用时关闭入口
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 2.dp, end = 6.dp, top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                IconButton(
                    onClick = { attachMenu = true },
                    enabled = !state.thinking
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加附件",
                        tint = if (state.thinking) {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
                DropdownMenu(
                    expanded = attachMenu,
                    onDismissRequest = { attachMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("从加密相册选择") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            attachMenu = false
                            onOpenVaultImagePicker()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("从加密文件选择") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            attachMenu = false
                            onOpenVaultFilePicker()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("从系统相册选择照片") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            attachMenu = false
                            onOpenPhotoPicker()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("拍照") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.AddAPhoto,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            attachMenu = false
                            val dir = File(context.cacheDir, "note-camera").apply { mkdirs() }
                            val file = File(dir, "chat-${UUID.randomUUID()}.jpg")
                            cameraFile = file
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            externalNotifier.onLaunch()
                            takePictureLauncher.launch(uri)
                        }
                    )
                }
            }
            OutlinedTextField(
                value = state.input,
                onValueChange = onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("发消息、直接提问，或点 + 选图片/文件问答") },
                maxLines = 3,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { sendWithBusyHint() })
            )
            Spacer(Modifier.width(4.dp))
            IconButton(
                onClick = sendWithBusyHint,
                enabled = (state.input.isNotBlank() || state.attachment != null) && !state.thinking
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "发送",
                    tint = if ((state.input.isNotBlank() || state.attachment != null) && !state.thinking) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    }
                )
            }
        }
        }
    }

    albumTarget?.let { ids ->
        InputDialog(
            title = "加入相册",
            label = "相册名（最多 40 字）",
            value = albumInput,
            onValueChange = { albumInput = it },
            onConfirm = {
                val album = albumInput.trim()
                if (album.isNotEmpty()) {
                    albumTarget = null
                    onMediaAction("add_to_album", ids, album, null)
                }
            },
            onDismiss = { albumTarget = null }
        )
    }

    tagTarget?.let { ids ->
        InputDialog(
            title = "添加标签",
            label = "标签（多个用逗号分隔，每个最多 20 字）",
            value = tagInput,
            onValueChange = { tagInput = it },
            onConfirm = {
                val tags = tagInput.split(',', '，', '、', ' ')
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)
                if (tags.isNotEmpty()) {
                    tagTarget = null
                    onMediaAction("update_tags", ids, null, tags)
                }
            },
            onDismiss = { tagTarget = null }
        )
    }
}

@Composable
private fun MessageItem(
    message: ChatMessage,
    loadPhoto: suspend (String, Boolean) -> ImageBitmap?,
    loadVideoThumb: suspend (String) -> ImageBitmap?,
    onConfirm: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onCopy: (String, String) -> Unit,
    onOpenItem: (String) -> Unit,
    onOpenMedia: (MediaSummary, Long) -> Unit,
    onOpenMediaGallery: () -> Unit,
    onOpenVideos: () -> Unit,
    onOpenItems: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenNote: (String) -> Unit,
    onOpenFiles: () -> Unit,
    onOpenFile: (FileSummary) -> Unit,
    onOpenTrash: () -> Unit,
    onPickAlbum: (List<String>) -> Unit,
    onPickTag: (List<String>) -> Unit,
    onTrash: (List<String>) -> Unit
) {
    val hasRichContent = message.cards.isNotEmpty() || message.pending != null
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (message.fromUser) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                    modifier = Modifier.fillMaxWidth(0.82f)
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        val preview = message.imagePreview
                        if (preview != null) {
                            Image(
                                bitmap = preview,
                                contentDescription = "已发送的图片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                            if (message.attachmentLabel.isNotBlank() && message.attachmentLabel != "图片") {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "（${message.attachmentLabel}）",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                        } else if (message.attachmentLabel.isNotBlank()) {
                            Text(
                                text = "（${message.attachmentLabel}）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                            )
                            Spacer(Modifier.height(2.dp))
                        } else if (message.hasImage) {
                            Text(
                                text = "（图片）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                            )
                            Spacer(Modifier.height(2.dp))
                        }
                        Text(
                            text = message.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
            return@Column
        }

        val isBubbleKind = !hasRichContent || message.text.isNotBlank()
        if (isBubbleKind) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
                border = BorderStroke(
                    1.dp,
                    if (message.kind == ChatTurnKind.ERROR) {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (message.kind == ChatTurnKind.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    if (message.kind == ChatTurnKind.FALLBACK) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            EntryChip("个人信息", Icons.Rounded.AccountCircle, onOpenItems)
                            EntryChip("笔记", Icons.Rounded.Description, onOpenNotes)
                            EntryChip("文件", Icons.Rounded.InsertDriveFile, onOpenFiles)
                            EntryChip("加密相册", Icons.Rounded.Image, onOpenMediaGallery)
                            EntryChip("加密视频", Icons.Rounded.Movie, onOpenVideos)
                            EntryChip("回收站", Icons.Rounded.Delete, onOpenTrash)
                        }
                    }
                }
            }
        }

        message.cards.forEach { card ->
            when (card) {
                is ResultCardData.Accounts -> AccountsCard(card.accounts, onCopy, onOpenItem)
                is ResultCardData.Notes -> NotesCard(card.notes, onOpenNote)
                is ResultCardData.Files -> FilesCard(card.files, onOpenFile)
                is ResultCardData.Rag -> RagCard(
                    answer = card.answer,
                    sources = card.sources,
                    onOpenNote = onOpenNote,
                    onOpenItem = onOpenItem,
                    onOpenFile = onOpenFile
                )
                is ResultCardData.Media -> MediaCard(
                    items = card.items,
                    loadPhoto = loadPhoto,
                    loadVideoThumb = loadVideoThumb,
                    onOpenMedia = onOpenMedia,
                    onPickAlbum = onPickAlbum,
                    onPickTag = onPickTag,
                    onTrash = onTrash
                )
                is ResultCardData.WriteDone -> WriteDoneCard(card.summary)
            }
        }

        message.pending?.let { pending ->
            ConfirmCard(
                pending = pending,
                state = message.pendingState,
                onConfirm = { onConfirm(message.id) },
                onCancel = { onCancel(message.id) }
            )
        }
    }
}

@Composable
private fun AccountsCard(
    accounts: List<AccountCard>,
    onCopy: (String, String) -> Unit,
    onOpenItem: (String) -> Unit
) {
    if (accounts.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        accounts.forEach { card ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(
                            icon = Icons.Rounded.AccountCircle,
                            size = 38.dp,
                            iconSize = 20.dp,
                            container = MaterialTheme.colorScheme.primaryContainer,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = card.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = card.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        PillBadge(text = card.typeLabel)
                    }
                    card.fields.forEach { field ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = field.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = field.value,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = if (field.secret) FontFamily.Monospace else null,
                                    fontWeight = if (field.secret) FontWeight.SemiBold else FontWeight.Normal,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            TextButton(onClick = { onCopy(field.value, field.label) }) { Text("复制") }
                        }
                    }
                    if (card.note.isNotBlank()) {
                        Text(
                            text = "备注：${card.note}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (card.tags.isNotEmpty()) {
                        Text(
                            text = "标签：${card.tags.joinToString("、")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "密码只在本卡片展示，不会出现在聊天文字中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { onOpenItem(card.id) }) { Text("打开条目") }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotesCard(
    notes: List<NoteSummary>,
    onOpenNote: (String) -> Unit
) {
    if (notes.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        notes.forEach { note ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { onOpenNote(note.id) },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(
                            icon = Icons.Rounded.Description,
                            size = 34.dp,
                            iconSize = 18.dp,
                            container = MaterialTheme.colorScheme.primaryContainer,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = note.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "更新于 ${formatNoteTime(note.updatedAt)} · ${note.charCount} 字",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        PillBadge(text = "笔记")
                    }
                    val noteBody = if (note.aiSummary.isNotBlank()) "AI 摘要：${note.aiSummary}" else note.snippet
                    if (noteBody.isNotBlank()) {
                        Text(
                            text = noteBody,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (note.tags.isNotEmpty() || note.aiTags.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            note.tags.forEach { tag -> PillBadge(text = "#$tag") }
                            note.aiTags.forEach { tag ->
                                PillBadge(
                                    text = "AI·$tag",
                                    container = MaterialTheme.colorScheme.tertiaryContainer,
                                    content = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                    Text(
                        text = "点击查看 / 编辑这条笔记",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun FilesCard(
    files: List<FileSummary>,
    onOpenFile: (FileSummary) -> Unit
) {
    if (files.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        files.forEach { file ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { onOpenFile(file) },
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(
                            icon = Icons.Rounded.InsertDriveFile,
                            size = 34.dp,
                            iconSize = 18.dp,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = file.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${FileSearch.typeLabel(file.name, file.mime)} · ${formatBytes(file.size)} · " +
                                    "位于「${FileSearch.folderLabel(file.folder)}」",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        PillBadge(text = "文件")
                    }
                    if (file.aiSummary.isNotBlank()) {
                        Text(
                            text = "AI 摘要：${file.aiSummary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (file.tags.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            file.tags.forEach { tag ->
                                PillBadge(
                                    text = "AI·$tag",
                                    container = MaterialTheme.colorScheme.tertiaryContainer,
                                    content = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                    Text(
                        text = "点击在「加密文件」中查看这个文件夹 · 更新于 ${formatNoteTime(file.updatedAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun RagCard(
    answer: String,
    sources: List<RagSource>,
    onOpenNote: (String) -> Unit,
    onOpenItem: (String) -> Unit,
    onOpenFile: (FileSummary) -> Unit
) {
    if (answer.isBlank()) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Rounded.AutoAwesome,
                    size = 34.dp,
                    iconSize = 18.dp,
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "根据资料回答",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "来自你的笔记、文件内容、账号备注与照片/视频描述",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (sources.isNotEmpty()) PillBadge(text = "${sources.size} 条来源")
            }
            Text(
                text = answer,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (sources.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                sources.forEach { source ->
                    RagSourceRow(source, onOpenNote, onOpenItem, onOpenFile)
                }
            }
        }
    }
}

@Composable
private fun RagSourceRow(
    source: RagSource,
    onOpenNote: (String) -> Unit,
    onOpenItem: (String) -> Unit,
    onOpenFile: (FileSummary) -> Unit
) {
    val open: (() -> Unit)? = when (source.kind) {
        KnowledgeKind.NOTE -> { { onOpenNote(source.refId) } }
        KnowledgeKind.FILE -> {
            {
                onOpenFile(FileSummary(id = source.refId, name = source.title, folder = source.folder))
            }
        }
        KnowledgeKind.ACCOUNT -> { { onOpenItem(source.refId) } }
        KnowledgeKind.MEDIA -> null
    }
    val base = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(10.dp))
    Column(
        modifier = (if (open != null) base.clickable { open() } else base).padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PillBadge(text = source.kind.label)
            Spacer(Modifier.width(8.dp))
            Text(
                text = source.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (open != null) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "打开来源",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (source.snippet.isNotBlank()) {
            Text(
                text = source.snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MediaCard(
    items: List<MediaSummary>,
    loadPhoto: suspend (String, Boolean) -> ImageBitmap?,
    loadVideoThumb: suspend (String) -> ImageBitmap?,
    onOpenMedia: (MediaSummary, Long) -> Unit,
    onPickAlbum: (List<String>) -> Unit,
    onPickTag: (List<String>) -> Unit,
    onTrash: (List<String>) -> Unit
) {
    if (items.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    rowItems.forEach { item ->
                        Box(Modifier.weight(1f)) {
                            MediaCell(
                                item = item,
                                loadPhoto = loadPhoto,
                                loadVideoThumb = loadVideoThumb,
                                onClick = { onOpenMedia(item, 0L) },
                                onOpenAt = { tMs -> onOpenMedia(item, tMs) },
                                onPickAlbum = { onPickAlbum(listOf(item.id)) },
                                onPickTag = { onPickTag(listOf(item.id)) },
                                onTrash = { onTrash(listOf(item.id)) }
                            )
                        }
                    }
                    if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MediaCell(
    item: MediaSummary,
    loadPhoto: suspend (String, Boolean) -> ImageBitmap?,
    loadVideoThumb: suspend (String) -> ImageBitmap?,
    onClick: () -> Unit,
    onOpenAt: (Long) -> Unit,
    onPickAlbum: () -> Unit,
    onPickTag: () -> Unit,
    onTrash: () -> Unit
) {
    var bitmap by remember(item.id) { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(item.id) {
        bitmap = if (item.isVideo) loadVideoThumb(item.id) else loadPhoto(item.id, true)
        loaded = true
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(if (item.isVideo) 16f / 10f else 1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!loaded) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Icon(
                    imageVector = if (item.isVideo) Icons.Rounded.Movie else Icons.Rounded.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp)
                )
            }
            if (item.isVideo) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color.Black.copy(alpha = 0.58f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = if (item.durationMs > 0) formatDuration(item.durationMs) else "视频",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }
        }
        Text(
            text = item.name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val meta = buildList {
            add(MediaSource.label(item.source, item.name))
            if (item.size > 0) add(formatBytes(item.size))
            if (item.album.isNotBlank()) add("相册·${item.album}")
        }.joinToString(" · ")
        Text(
            text = meta,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.tags.isNotEmpty()) {
            Text(
                text = "标签：${item.tags.joinToString("、")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (item.isVideo && item.matchedSegments.isNotEmpty()) {
            Text(
                text = "命中时间点（点击跳转播放）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            item.matchedSegments.forEach { hit ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .clickable { onOpenAt(hit.tMs) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "▶ ${formatDuration(hit.tMs)}  ${hit.desc}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    if (hit.tags.isNotEmpty()) {
                        Text(
                            text = hit.tags.joinToString("、"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.72f)
                        )
                    }
                }
            }
        }
        if (item.isVideo) {
            val status = item.videoIndexStatus
            if (status != null && status != VideoIndexStatus.COMPLETED && status != VideoIndexStatus.FAILED) {
                Text(
                    text = "索引中，可先播放或稍后搜索（${item.videoIndexProcessed}/${item.videoIndexTotal} 帧）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            CellAction("相册", onPickAlbum)
            CellAction("标签", onPickTag)
            CellAction("删除", onTrash, danger = true)
        }
    }
}

@Composable
private fun CellAction(text: String, onClick: () -> Unit, danger: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    )
}

@Composable
private fun WriteDoneCard(summary: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}

@Composable
private fun ConfirmCard(
    pending: PendingAction,
    state: PendingState,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "需要确认",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                PillBadge(
                    text = if (pending.reversible) "可撤销" else "不可撤销",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    content = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Text(
                text = pending.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (pending.affectedLabels.isNotEmpty()) {
                Text(
                    text = "影响对象：" + pending.affectedLabels.distinct().joinToString("、"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when (state) {
                PendingState.WAITING -> {
                    Text(
                        text = "点击确认前不会做任何修改。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppButton(text = "确认执行", onClick = onConfirm, modifier = Modifier.weight(1f))
                        AppOutlinedButton(text = "取消", onClick = onCancel, modifier = Modifier.weight(1f))
                    }
                }
                PendingState.CONFIRMED -> Text(
                    text = "已确认，操作已执行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                PendingState.CANCELLED -> Text(
                    text = "已取消，未做任何修改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PendingState.EXPIRED -> Text(
                    text = "确认已失效，请重新发起操作。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                PendingState.NONE -> Unit
            }
        }
    }
}

@Composable
private fun ThinkingBubble(text: String) {
    // 等待时每秒更新已用时间；超过 3 秒给出说明与更快的替代方式，避免用户以为卡死
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            seconds += 1
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = if (seconds > 0) "$text（已用 ${seconds} 秒）" else text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (seconds >= 3) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (text.startsWith("正在理解")) {
                            "本地模型在手机上思考较慢：首次使用要先加载模型，通常会多等几秒。问「某网站或某条目的密码、账号」会直接按关键词查找，不用等模型。"
                        } else {
                            "本地模型在手机上识别需要几秒，请稍候…"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryChip(text: String, icon: ImageVector?, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun InputDialog(
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = value.isNotBlank()) { Text("下一步") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
