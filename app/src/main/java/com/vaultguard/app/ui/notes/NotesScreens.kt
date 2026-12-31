package com.vaultguard.app.ui.notes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.ai.tools.NoteSummary
import com.vaultguard.app.core.model.Note
import com.vaultguard.app.core.model.NoteMeta
import com.vaultguard.app.ui.common.AiDigestCard
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge
import com.vaultguard.app.ui.common.VaultTextField
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 笔记时间显示（列表 / 聊天卡片共用） */
internal fun formatNoteTime(ms: Long): String =
    if (ms <= 0L) "—" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))

/** 标签输入框解析：支持中文逗号、顿号、分号与空白分隔；去重并限制最多 20 个 */
internal fun parseNoteTags(input: String): List<String> =
    input.split(Regex("[，,、;；\\s]+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { it.take(20) }
        .distinct()
        .take(20)

/**
 * 笔记列表：顶部搜索框（走加密全文倒排索引），下方为笔记卡片；
 * 点击卡片进入编辑，点删除需二次确认（移入回收站，可恢复）。
 */
@Composable
fun NotesListScreen(
    notes: List<NoteMeta>,
    busy: Boolean,
    onOpen: (String) -> Unit,
    onDelete: (NoteMeta) -> Unit,
    onSearch: suspend (String) -> List<NoteSummary>
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<NoteSummary>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<NoteMeta?>(null) }

    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) {
            results = null
            searching = false
            return@LaunchedEffect
        }
        searching = true
        results = onSearch(q)
        searching = false
    }

    Column(Modifier.fillMaxSize()) {
        VaultTextField(
            value = query,
            onValueChange = { query = it.take(60) },
            label = "搜索笔记（标题、正文、标签）",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清空搜索")
                    }
                } else {
                    Icon(
                        Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
        Text(
            text = "笔记正文逐条加密保存；搜索走本地加密倒排索引（含 AI 摘要与标签），不联网。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
        )

        val activeQuery = query.trim()
        val searchingNow = searching && activeQuery.isNotEmpty()
        if (searchingNow) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "正在搜索…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (activeQuery.isEmpty()) {
            if (notes.isEmpty()) {
                EmptyNotesHint(
                    title = "还没有笔记",
                    message = "点右下角 + 新建，或在聊天里说“帮我记一条笔记……”；写操作同样走确认卡与审计。"
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(notes, key = { it.id }) { meta ->
                        NoteRowCard(
                            title = meta.title,
                            preview = meta.preview,
                            aiSummary = meta.aiSummary,
                            tags = meta.tags,
                            aiTags = meta.aiTags,
                            metaLine = "更新于 ${formatNoteTime(meta.updatedAt)} · ${meta.charCount} 字",
                            onClick = { onOpen(meta.id) },
                            onDelete = { pendingDelete = meta }
                        )
                    }
                }
            }
        } else {
            val found = results.orEmpty()
            if (found.isEmpty() && !searchingNow) {
                EmptyNotesHint(
                    title = "没有找到匹配的笔记",
                    message = "换个关键词试试；搜索会匹配标题、正文和标签。"
                )
            } else if (found.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(found, key = { it.id }) { hit ->
                        NoteRowCard(
                            title = hit.title,
                            preview = hit.snippet,
                            aiSummary = hit.aiSummary,
                            tags = hit.tags,
                            aiTags = hit.aiTags,
                            metaLine = "更新于 ${formatNoteTime(hit.updatedAt)} · ${hit.charCount} 字",
                            onClick = { onOpen(hit.id) },
                            onDelete = null
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { meta ->
        ConfirmDialog(
            title = "把这条笔记移入回收站？",
            message = "《${meta.title.take(20)}》会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                pendingDelete = null
                onDelete(meta)
            },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
private fun EmptyNotesHint(title: String, message: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        IconTile(
            icon = Icons.Rounded.Description,
            size = 52.dp,
            iconSize = 26.dp,
            container = MaterialTheme.colorScheme.surfaceVariant,
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun NoteRowCard(
    title: String,
    preview: String,
    tags: List<String>,
    metaLine: String,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
    aiSummary: String = "",
    aiTags: List<String> = emptyList()
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = Icons.Rounded.Description,
                    size = 36.dp,
                    iconSize = 18.dp,
                    container = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            // 生成过 AI 摘要的笔记优先展示摘要（更短更有用），否则展示正文开头
            val previewText = if (aiSummary.isNotBlank()) "AI 摘要：$aiSummary" else preview
            if (previewText.isNotBlank()) {
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (aiSummary.isNotBlank()) 3 else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (tags.isNotEmpty() || aiTags.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tags.forEach { tag -> PillBadge(text = "#$tag") }
                    aiTags.forEach { tag ->
                        PillBadge(
                            text = "AI·$tag",
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            content = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
        }
    }
}

/**
 * 笔记详情 / 编辑：标题 + 正文 + 标签；标题可留空（自动取正文首行）。
 * 已存在的笔记可移入回收站（二次确认）。
 */
@Composable
fun NoteEditorScreen(
    noteId: String?,
    busy: Boolean,
    loadNote: suspend (String) -> Note?,
    onSave: (id: String?, title: String, content: String, tags: List<String>) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    aiSummary: String = "",
    aiTags: List<String> = emptyList(),
    onGenerateDigest: (String) -> Unit = {}
) {
    var loading by remember(noteId) { mutableStateOf(noteId != null) }
    var notFound by remember(noteId) { mutableStateOf(false) }
    var title by remember(noteId) { mutableStateOf("") }
    var content by remember(noteId) { mutableStateOf("") }
    var tagsInput by remember(noteId) { mutableStateOf("") }
    var confirmDelete by remember(noteId) { mutableStateOf(false) }
    // 载入时的原始值：用于判断是否有未保存的修改（有修改时不允许生成摘要，避免摘要与已保存正文不一致）
    var originalTitle by remember(noteId) { mutableStateOf("") }
    var originalContent by remember(noteId) { mutableStateOf("") }
    var originalTags by remember(noteId) { mutableStateOf(emptyList<String>()) }

    LaunchedEffect(noteId) {
        if (noteId != null) {
            val note = loadNote(noteId)
            if (note == null) {
                notFound = true
            } else {
                title = note.title
                content = note.content
                tagsInput = note.tags.joinToString("，")
                originalTitle = note.title
                originalContent = note.content
                originalTags = note.tags
            }
            loading = false
        }
    }

    when {
        loading -> Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(strokeWidth = 3.dp)
            Spacer(Modifier.height(10.dp))
            Text(
                text = "正在解密笔记…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        notFound -> Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "没有找到这条笔记",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "它可能已被删除或移入回收站。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            AppButton(text = "返回笔记列表", onClick = onBack)
        }

        else -> Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VaultTextField(
                value = title,
                onValueChange = { title = it.take(80) },
                label = "标题（可留空，自动取正文首行）"
            )
            VaultTextField(
                value = content,
                onValueChange = { content = it.take(10_000) },
                label = "正文",
                singleLine = false,
                modifier = Modifier.heightIn(min = 200.dp)
            )
            VaultTextField(
                value = tagsInput,
                onValueChange = { tagsInput = it.take(300) },
                label = "标签（用逗号或空格分隔，最多 20 个）"
            )
            Text(
                text = "共 ${content.length} 字 · 正文与标签加密保存，仅在本机解锁后可见。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (noteId != null) {
                val dirty = title.trim() != originalTitle.trim() ||
                    content.trim() != originalContent.trim() ||
                    parseNoteTags(tagsInput) != originalTags
                val canGenerate = !dirty && originalContent.isNotBlank()
                val blockedReason = when {
                    dirty -> "笔记有未保存的修改，请先保存后再生成，避免摘要与正文不一致。"
                    originalContent.isBlank() -> "正文为空，无法生成摘要。"
                    else -> null
                }
                AiDigestCard(
                    summary = aiSummary,
                    tags = aiTags,
                    busy = busy,
                    canGenerate = canGenerate,
                    blockedReason = blockedReason,
                    emptyHint = "还没有生成。点「生成」让本地模型阅读这条已保存的笔记，自动写出摘要和标签。",
                    onGenerate = { onGenerateDigest(noteId) }
                )
            }
            AppButton(
                text = if (noteId == null) "保存笔记" else "保存修改",
                enabled = !busy && (title.isNotBlank() || content.isNotBlank()),
                onClick = { onSave(noteId, title, content, parseNoteTags(tagsInput)) },
                modifier = Modifier.fillMaxWidth()
            )
            if (noteId != null) {
                AppOutlinedButton(
                    text = "移入回收站",
                    icon = Icons.Rounded.Delete,
                    danger = true,
                    enabled = !busy,
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (confirmDelete && noteId != null) {
        ConfirmDialog(
            title = "把这条笔记移入回收站？",
            message = "笔记会移入回收站，可在回收站恢复；清空回收站后才会永久删除。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                confirmDelete = false
                onDelete(noteId)
            },
            onDismiss = { confirmDelete = false }
        )
    }
}
