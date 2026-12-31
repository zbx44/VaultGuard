package com.vaultguard.app.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.ai.tools.FileSummary
import com.vaultguard.app.core.file.FilePreview
import com.vaultguard.app.core.file.FileSearch
import com.vaultguard.app.core.model.FileMeta
import com.vaultguard.app.ui.common.ConfirmDialog
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge
import com.vaultguard.app.ui.common.VaultTextField
import com.vaultguard.app.ui.media.formatBytes
import com.vaultguard.app.ui.notes.formatNoteTime

private fun fileIcon(name: String, mime: String): ImageVector = when (FileSearch.typeLabel(name, mime)) {
    "图片" -> Icons.Rounded.Image
    "视频" -> Icons.Rounded.Movie
    else -> Icons.Rounded.Description
}

private fun fileMetaLine(name: String, mime: String, size: Long): String =
    "${FileSearch.typeLabel(name, mime)} · ${formatBytes(size)}"

/**
 * 加密文件列表：虚拟文件夹（根目录 / 多级子文件夹）+ 搜索 + 导入（右上角或底部入口由 VaultApp 提供 FAB）；
 * 每个文件可查看（文本 / Markdown / HTML / Office 等可直接打开）、下载到手机、改名、移动到其他文件夹、
 * 移入回收站（二次确认，可恢复）。导入只复制一份加密密文，不改动手机里的原文件；任意类型都可加密与下载。
 */
@Composable
fun FilesListScreen(
    files: List<FileMeta>,
    currentFolder: String,
    busy: Boolean,
    onOpenFolder: (String) -> Unit,
    onImport: () -> Unit,
    onView: (FileMeta) -> Unit = {},
    onDownload: (FileMeta) -> Unit = {},
    onRename: (FileMeta, String) -> Unit,
    onMove: (FileMeta, String) -> Unit,
    onDelete: (FileMeta) -> Unit,
    onSearch: suspend (String) -> List<FileSummary>
) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<FileSummary>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<FileMeta?>(null) }
    var renameTarget by remember { mutableStateOf<FileMeta?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var moveTarget by remember { mutableStateOf<FileMeta?>(null) }
    var moveInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<FileMeta?>(null) }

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

    val childFolders = remember(files, currentFolder) {
        files.asSequence()
            .map { it.folder }
            .filter { it != currentFolder && FileSearch.inFolder(it, currentFolder) }
            .map { FileSearch.childName(it, currentFolder) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()
    }
    val folderCounts = remember(files, currentFolder, childFolders) {
        childFolders.associateWith { name ->
            val path = if (currentFolder.isEmpty()) name else "$currentFolder/$name"
            files.count { FileSearch.inFolder(it.folder, path) }
        }
    }
    val visibleFiles = remember(files, currentFolder) {
        files.filter { it.folder == currentFolder }.sortedByDescending { it.updatedAt }
    }

    Column(Modifier.fillMaxSize()) {
        VaultTextField(
            value = query,
            onValueChange = { query = it.take(FileSearch.MAX_QUERY) },
            label = "搜索文件（文件名、文件夹、类型、AI 摘要与标签）",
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

        val activeQuery = query.trim()
        if (activeQuery.isEmpty()) {
            // 文件夹面包屑：根目录 / 工作 / 合同
            val crumbs = remember(currentFolder) {
                val list = ArrayList<Pair<String, String>>()
                list.add("根目录" to "")
                var acc = ""
                for (seg in currentFolder.split('/').filter { it.isNotEmpty() }) {
                    acc = if (acc.isEmpty()) seg else "$acc/$seg"
                    list.add(seg to acc)
                }
                list
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                crumbs.forEachIndexed { index, (label, path) ->
                    if (index > 0) {
                        Text(
                            text = "/",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val isCurrent = index == crumbs.lastIndex
                    TextButton(
                        onClick = { if (!isCurrent) onOpenFolder(path) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isCurrent) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary
                        )
                    }
                }
                TextButton(
                    onClick = onImport,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("＋ 导入文件", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = "任意类型文件（文档、表格、PDF、文本、网页、压缩包、安装包等）都可加密保存与下载；" +
                    "文本 / Markdown / HTML / Word / Excel / PowerPoint 可直接查看。导入只复制密文，不改原文件。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
            )
        } else if (searching) {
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
            if (childFolders.isEmpty() && visibleFiles.isEmpty()) {
                EmptyFilesHint(
                    title = if (currentFolder.isEmpty()) "还没有加密文件" else "这个文件夹是空的",
                    message = "点「＋ 导入文件」从手机里选择已有文件（可多选），或在聊天里说“找一下预算表的文件”。"
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(childFolders, key = { "folder-$it" }) { name ->
                        val path = if (currentFolder.isEmpty()) name else "$currentFolder/$name"
                        FolderRow(
                            name = name,
                            count = folderCounts[name] ?: 0,
                            onClick = { onOpenFolder(path) }
                        )
                    }
                    items(visibleFiles, key = { it.id }) { meta ->
                        FileRow(
                            title = meta.name,
                            meta = fileMetaLine(meta.name, meta.mime, meta.size) +
                                " · 更新于 ${formatNoteTime(meta.updatedAt)}",
                            icon = fileIcon(meta.name, meta.mime),
                            aiSummary = meta.aiSummary,
                            aiTags = meta.aiTags,
                            onClick = { actionTarget = meta }
                        )
                    }
                }
            }
        } else {
            val found = results.orEmpty()
            if (found.isEmpty() && !searching) {
                EmptyFilesHint(
                    title = "没有找到匹配的文件",
                    message = "换个关键词试试；搜索会匹配文件名、所在文件夹、文件类型，以及已生成的 AI 摘要和标签。"
                )
            } else if (found.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(found, key = { it.id }) { hit ->
                        FileRow(
                            title = hit.name,
                            meta = "${FileSearch.typeLabel(hit.name, hit.mime)} · ${formatBytes(hit.size)} · " +
                                "位于「${FileSearch.folderLabel(hit.folder)}」",
                            icon = fileIcon(hit.name, hit.mime),
                            aiSummary = hit.aiSummary,
                            aiTags = hit.tags,
                            onClick = {
                                query = ""
                                onOpenFolder(hit.folder)
                            }
                        )
                    }
                }
            }
        }
    }

    actionTarget?.let { meta ->
        AlertDialog(
            onDismissRequest = { actionTarget = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(meta.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = fileMetaLine(meta.name, meta.mime, meta.size) +
                            " · 位于「${FileSearch.folderLabel(meta.folder)}」",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (FilePreview.canView(meta.name, meta.mime)) {
                        TextButton(
                            onClick = {
                                actionTarget = null
                                onView(meta)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("直接查看") }
                    }
                    TextButton(
                        onClick = {
                            actionTarget = null
                            onDownload(meta)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("下载到手机") }
                    TextButton(
                        onClick = {
                            actionTarget = null
                            renameInput = meta.name
                            renameTarget = meta
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("改名") }
                    TextButton(
                        onClick = {
                            actionTarget = null
                            moveInput = meta.folder
                            moveTarget = meta
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("移动到文件夹") }
                    TextButton(
                        onClick = {
                            actionTarget = null
                            deleteTarget = meta
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("移入回收站", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { actionTarget = null }) { Text("取消") } }
        )
    }

    renameTarget?.let { meta ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("给文件改名", style = MaterialTheme.typography.titleLarge) },
            text = {
                VaultTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it.take(FileSearch.MAX_NAME) },
                    label = "新文件名（含扩展名）"
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && FileSearch.isValidName(renameInput),
                    onClick = {
                        val target = meta
                        renameTarget = null
                        onRename(target, renameInput.trim())
                    }
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("取消") } }
        )
    }

    moveTarget?.let { meta ->
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("移动文件", style = MaterialTheme.typography.titleLarge) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    VaultTextField(
                        value = moveInput,
                        onValueChange = { moveInput = it.take(FileSearch.MAX_FOLDER) },
                        label = "目标文件夹（留空或“根目录”移到根目录，多级用 / 分隔）"
                    )
                    Text(
                        text = "当前位于「${FileSearch.folderLabel(meta.folder)}」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val target = meta
                        moveTarget = null
                        onMove(target, FileSearch.normalizeFolder(moveInput))
                    }
                ) { Text("移动") }
            },
            dismissButton = { TextButton(onClick = { moveTarget = null }) { Text("取消") } }
        )
    }

    deleteTarget?.let { meta ->
        ConfirmDialog(
            title = "把文件移入回收站？",
            message = "「${meta.name.take(30)}」会移入回收站，可在回收站恢复；清空回收站后才会永久删除密文。",
            confirmText = "移入回收站",
            danger = true,
            onConfirm = {
                deleteTarget = null
                onDelete(meta)
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun EmptyFilesHint(title: String, message: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        IconTile(
            icon = Icons.Rounded.InsertDriveFile,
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
private fun FolderRow(name: String, count: Int, onClick: () -> Unit) {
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
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconTile(
                icon = Icons.Rounded.Folder,
                size = 38.dp,
                iconSize = 20.dp,
                container = MaterialTheme.colorScheme.secondaryContainer,
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            PillBadge(text = "$count 个文件")
        }
    }
}

@Composable
private fun FileRow(
    title: String,
    meta: String,
    icon: ImageVector,
    onClick: () -> Unit,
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
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(
                    icon = icon,
                    size = 38.dp,
                    iconSize = 20.dp,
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
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onClick) { Text("操作") }
            }
            if (aiSummary.isNotBlank()) {
                Text(
                    text = "AI 摘要：$aiSummary",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (aiTags.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
