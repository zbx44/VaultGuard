package com.vaultguard.app.ui.uc

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.uc.Aes128Key
import com.vaultguard.app.core.uc.SafDocuments
import com.vaultguard.app.core.uc.UcDocument
import com.vaultguard.app.core.uc.UcFormatDetector
import com.vaultguard.app.core.uc.UcImportBatchResult
import com.vaultguard.app.core.uc.UcImportRequest
import com.vaultguard.app.core.uc.UcInputKind
import com.vaultguard.app.core.uc.UcLocalScan
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.common.SectionCard
import com.vaultguard.app.ui.media.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class FolderScan(
    val treeUri: Uri,
    val docs: List<UcDocument>
)

/** 待导入清单中的一项：key 用于去重，request 按清单顺序逐个交给导入器 */
private data class UcQueueItem(
    val key: String,
    val request: UcImportRequest,
    val isPlaylist: Boolean
)

private data class FileScanOutcome(
    val items: List<UcQueueItem>,
    val playlistCount: Int,
    val unsupportedCount: Int,
    val unreadableCount: Int
)

private fun UcImportRequest.queueKey(): String = when (this) {
    is UcImportRequest.SingleFile -> "file:$uri"
    is UcImportRequest.Playlist -> "playlist:$treeUri|$playlistUri"
}

private fun sniffPickedFile(context: Context, uri: Uri, name: String): UcInputKind? =
    runCatching {
        val input = SafDocuments.openInput(context, uri) ?: return@runCatching null
        input.use { stream ->
            val head = ByteArray(UcFormatDetector.SNIFF_BYTES)
            var read = 0
            while (read < head.size) {
                val n = stream.read(head, read, head.size - read)
                if (n < 0) break
                read += n
            }
            UcFormatDetector.sniff(head.copyOf(read), name)
        }
    }.getOrNull()

private fun scanPickedFiles(context: Context, uris: List<Uri>): FileScanOutcome {
    val items = ArrayList<UcQueueItem>()
    var playlistCount = 0
    var unsupportedCount = 0
    var unreadableCount = 0
    for (uri in uris) {
        val name = SafDocuments.displayName(context, uri)
        when (sniffPickedFile(context, uri, name)) {
            UcInputKind.SINGLE_VIDEO -> {
                val request = UcImportRequest.SingleFile(uri, name)
                items.add(UcQueueItem(request.queueKey(), request, isPlaylist = false))
            }
            UcInputKind.HLS_PLAYLIST -> playlistCount++
            UcInputKind.UNSUPPORTED -> unsupportedCount++
            null -> unreadableCount++
        }
    }
    return FileScanOutcome(items, playlistCount, unsupportedCount, unreadableCount)
}

/**
 * 导入 UC 视频页：
 * - 支持多选：文件夹内可勾选多个 m3u8（也可连续选择多个文件夹），视频文件可一次多选；
 *   选中的项目先加入「待导入清单」，确认后按顺序批量导入；
 * - 导入进度固定显示在界面最上方；导入期间除「取消导入」外，页面其余操作全部锁定、系统返回键也被拦截；
 * - 方式一（推荐）：SAF 选择包含 m3u8 + ts 分片的文件夹（标准 HLS / AES-128）；
 * - 方式二：选择可识别视频流文件（MP4 / TS / MKV 等，含 UC 导出的 .dat/.uc 若为明文流）；
 * - 可选标准 AES-128 密钥文件（16 字节原始密钥或 32 位十六进制文本）；
 * - 无法识别的私有加密格式会明确提示「请先从 UC 导出为 MP4 再导入」。
 */
@Composable
fun UcImportScreen(
    progress: String?,
    error: String?,
    onDismissError: () -> Unit,
    onStartImport: (
        requests: List<UcImportRequest>,
        keyBytes: ByteArray?,
        onFinished: (UcImportBatchResult) -> Unit
    ) -> Unit,
    onOpenAfterImport: (UcImportBatchResult) -> Unit,
    onCancelImport: () -> Unit
) {
    val context = LocalContext.current
    val externalNotifier = LocalExternalLaunchNotifier.current
    val scope = rememberCoroutineScope()
    val importing = progress != null

    var keyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var keyName by remember { mutableStateOf<String?>(null) }
    var folderScan by remember { mutableStateOf<FolderScan?>(null) }
    var selectedDocs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var folderHint by remember { mutableStateOf<String?>(null) }
    var fileHint by remember { mutableStateOf<String?>(null) }
    var scanningFiles by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf<List<UcQueueItem>>(emptyList()) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var scannedFiles by remember { mutableStateOf<List<String>>(emptyList()) }

    // 导入期间拦截系统返回键/手势，只允许通过界面上的「取消导入」结束
    BackHandler(enabled = importing) { }

    LaunchedEffect(Unit) {
        // 自动扫描 UC 私有/下载目录仅作辅助提示（Android 11+ 通常不可读，失败不影响导入）
        scannedFiles = withContext(Dispatchers.IO) {
            runCatching { UcLocalScan.scan().map { it.name } }.getOrDefault(emptyList())
        }
    }

    fun enqueue(items: List<UcQueueItem>): Int {
        val existing = queue.map { it.key }.toSet()
        val fresh = items.filter { it.key !in existing }
        if (fresh.isNotEmpty()) queue = queue + fresh
        return fresh.size
    }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val docs = runCatching { SafDocuments.listChildren(context, uri) }.getOrDefault(emptyList())
            val m3u8 = docs.filter { it.name.endsWith(".m3u8", ignoreCase = true) }
            folderScan = FolderScan(uri, m3u8)
            selectedDocs = m3u8.map { it.uri.toString() }.toSet()
            folderHint = null
            if (m3u8.isEmpty()) {
                localMessage = "所选文件夹中没有找到 .m3u8 索引文件。请选择包含 m3u8 与 ts 分片的文件夹，或改用「选择视频文件」。"
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            scanningFiles = true
            fileHint = null
            scope.launch {
                val outcome = withContext(Dispatchers.IO) { scanPickedFiles(context, uris) }
                val added = enqueue(outcome.items)
                scanningFiles = false
                val duplicated = outcome.items.size - added
                val parts = ArrayList<String>()
                if (added > 0) parts.add("已加入 $added 个视频到待导入清单，可在下方开始导入")
                if (duplicated > 0) parts.add("$duplicated 个已在清单中")
                if (outcome.playlistCount > 0) parts.add("${outcome.playlistCount} 个 m3u8 请用「选择文件夹」并勾选导入")
                if (outcome.unsupportedCount > 0) parts.add("${outcome.unsupportedCount} 个无法识别（UC 私有格式请先导出为 MP4）")
                if (outcome.unreadableCount > 0) parts.add("${outcome.unreadableCount} 个无法读取")
                fileHint = parts.joinToString("；").ifBlank { "没有可加入待导入清单的视频" }
            }
        }
    }

    val keyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = SafDocuments.displayName(context, uri)
            val bytes = SafDocuments.readBytes(context, uri, 4096)
            val parsed = bytes?.let { Aes128Key.parse(it) }
            if (parsed == null) {
                localMessage = "所选文件不是标准 AES-128 密钥：需要 16 字节原始密钥或 32 位十六进制文本。"
            } else {
                keyBytes = parsed
                keyName = name
            }
        }
    }

    fun startImport() {
        if (importing || scanningFiles || queue.isEmpty()) return
        val requests = queue.map { it.request }
        onStartImport(requests, keyBytes) { result ->
            // 只移除本次已成功入库的项；失败/取消未完成的项保留，方便处理后重试
            queue = queue.filterIndexed { index, _ -> index !in result.succeededIndexes }
            if (!result.cancelled && result.failures.isEmpty() && result.successIds.isNotEmpty()) {
                onOpenAfterImport(result)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // 导入进度固定在最上方：滚动内容不会把它顶走，导入时始终可见
        if (progress != null) {
            ImportProgressPanel(
                progress = progress,
                onCancelImport = onCancelImport,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SectionCard(
                    title = "导入 UC 视频",
                    subtitle = "解密/合并后的字节流直接按 1 MiB 分块加密为 SYV1 密文，不产生明文临时文件；导入可取消，失败自动回滚。"
                ) {
                    Text(
                        text = "支持多选：文件夹内可勾选多个 m3u8（可连续选择多个文件夹加入清单），视频文件也可一次多选；" +
                            "在下方「待导入清单」确认后按顺序批量加密导入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "支持范围：① 单个可直接识别的视频流文件（MP4 / TS / MKV 等，包括 UC 导出的明文 .dat/.uc）；" +
                            "② 标准 HLS 分片集（m3u8 + ts，含标准 AES-128 加密，密钥来自 #EXT-X-KEY 或下方手动选择）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "UC 私有加密格式无法离线解密：遇到时会提示「请先在 UC 浏览器中导出为 MP4 再导入」，不会静默失败。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SectionCard(
                    title = "方式一：选择文件夹（m3u8 + ts 分片，可多选）",
                    subtitle = "推荐。选中文件夹后勾选要导入的视频加入清单；还可再次选择其他文件夹继续添加。"
                ) {
                    AppButton(
                        text = "选择文件夹",
                        icon = Icons.Rounded.FolderOpen,
                        onClick = {
                            externalNotifier.onLaunch()
                            folderLauncher.launch(null)
                        },
                        enabled = !importing && !scanningFiles,
                        modifier = Modifier.fillMaxWidth()
                    )
                    val scan = folderScan
                    if (scan != null && scan.docs.isNotEmpty()) {
                        val allSelected = selectedDocs.size == scan.docs.size
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = {
                                selectedDocs = if (allSelected) {
                                    emptySet()
                                } else {
                                    scan.docs.map { it.uri.toString() }.toSet()
                                }
                            }) {
                                Text(if (allSelected) "取消全选" else "全选")
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "已勾选 ${selectedDocs.size} / ${scan.docs.size} 个",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "该文件夹中找到以下 m3u8，勾选后加入待导入清单：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        scan.docs.forEach { doc ->
                            val key = doc.uri.toString()
                            val checked = key in selectedDocs
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !importing) {
                                        selectedDocs = if (checked) selectedDocs - key else selectedDocs + key
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { want ->
                                        selectedDocs = if (want) selectedDocs + key else selectedDocs - key
                                    },
                                    enabled = !importing
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Rounded.VideoLibrary,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = doc.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (doc.size > 0) {
                                        Text(
                                            text = formatBytes(doc.size),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        AppButton(
                            text = if (selectedDocs.isEmpty()) {
                                "请先勾选要导入的视频"
                            } else {
                                "加入待导入清单（${selectedDocs.size} 个）"
                            },
                            icon = Icons.Rounded.VideoLibrary,
                            onClick = {
                                val items = scan.docs
                                    .filter { it.uri.toString() in selectedDocs }
                                    .map { doc ->
                                        val request = UcImportRequest.Playlist(scan.treeUri, doc.uri, doc.name)
                                        UcQueueItem(request.queueKey(), request, isPlaylist = true)
                                    }
                                val added = enqueue(items)
                                folderScan = null
                                selectedDocs = emptySet()
                                folderHint = if (added > 0) {
                                    "已加入 $added 个视频到待导入清单，可在下方开始导入；可继续选择其他文件夹或视频文件。"
                                } else {
                                    "所选视频已在待导入清单中。"
                                }
                            },
                            enabled = selectedDocs.isNotEmpty() && !importing,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (scan != null) {
                        Text(
                            text = "未找到 .m3u8 索引文件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    folderHint?.let { hint ->
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                SectionCard(
                    title = "方式二：选择视频文件（可多选）",
                    subtitle = "适用于 UC 导出为 MP4 的文件，或未加密的单个视频流；一次可选择多个文件。"
                ) {
                    AppOutlinedButton(
                        text = if (scanningFiles) "正在检查所选文件…" else "选择视频文件（可多选）",
                        icon = Icons.Rounded.Movie,
                        onClick = {
                            externalNotifier.onLaunch()
                            fileLauncher.launch(arrayOf("*/*"))
                        },
                        enabled = !importing && !scanningFiles,
                        modifier = Modifier.fillMaxWidth()
                    )
                    fileHint?.let { hint ->
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                SectionCard(
                    title = "AES-128 密钥文件（可选）",
                    subtitle = "仅当 m3u8 使用标准 AES-128 且密钥文件不在同一文件夹时需要手动选择。"
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = keyName?.let { "已选择：$it（16 字节密钥）" } ?: "未选择密钥文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    AppOutlinedButton(
                        text = if (keyBytes == null) "选择密钥文件" else "更换密钥文件",
                        onClick = {
                            externalNotifier.onLaunch()
                            keyLauncher.launch(arrayOf("*/*"))
                        },
                        enabled = !importing,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (keyBytes != null) {
                        TextButton(
                            onClick = { keyBytes = null; keyName = null },
                            enabled = !importing
                        ) { Text("清除已选密钥") }
                    }
                }

                SectionCard(
                    title = "待导入清单（${queue.size} 个）",
                    subtitle = "开始后按清单顺序逐个加密导入；导入期间仅可取消导入，其余操作全部锁定。"
                ) {
                    if (queue.isEmpty()) {
                        Text(
                            text = "还没有待导入的视频：请从上方「选择文件夹」勾选 m3u8，或「选择视频文件」多选加入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        queue.forEachIndexed { index, item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (item.isPlaylist) Icons.Rounded.VideoLibrary else Icons.Rounded.Movie,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = item.request.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (item.isPlaylist) "m3u8 分片集（${index + 1}）" else "视频文件（${index + 1}）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        queue = queue.filterIndexed { i, _ -> i != index }
                                    },
                                    enabled = !importing,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "从清单移除",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { queue = emptyList() },
                                enabled = !importing
                            ) { Text("清空清单") }
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "共 ${queue.size} 个视频",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AppButton(
                            text = "开始导入（${queue.size} 个）",
                            icon = Icons.Rounded.VideoLibrary,
                            onClick = { startImport() },
                            enabled = !importing && !scanningFiles,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                SectionCard(
                    title = "自动扫描 UC 下载目录（仅辅助）",
                    subtitle = "Android 11+ 不允许应用直接读取其他应用的下载目录，这里只作提示；实际导入请使用上方 SAF 选择器。"
                ) {
                    if (scannedFiles.isEmpty()) {
                        Text(
                            text = "未发现可直接读取的 UC 下载目录。请在 UC 浏览器中把视频导出到「文件」后，用上方选择器导入；私有加密格式请先导出为 MP4。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "发现 ${scannedFiles.size} 个候选文件：${scannedFiles.take(5).joinToString("、")}" +
                                if (scannedFiles.size > 5) " 等" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "系统可能限制应用直接读取这些文件；若读取失败，请改用上方文件夹/文件选择器授权。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            // 导入期间在滚动内容上方盖一层透明拦截层：除顶部进度卡里的「取消导入」外，任何点击/滚动都不生效
            if (importing) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.background.copy(alpha = 0.72f))
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                )
            }
        }
    }

    localMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { localMessage = null },
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("提示", style = MaterialTheme.typography.titleLarge) },
            text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = { localMessage = null }) { Text("知道了") } }
        )
    }

    error?.let { message ->
        val partial = error.startsWith("已成功导入")
        AlertDialog(
            onDismissRequest = onDismissError,
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    if (partial) "部分视频未能导入" else "无法导入",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = onDismissError) { Text("知道了") } }
        )
    }
}

@Composable
private fun ImportProgressPanel(
    progress: String,
    onCancelImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        shadowElevation = 3.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "正在导入 UC 视频",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = progress,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "导入进行中，仅可取消导入；其他操作已锁定。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            AppOutlinedButton(
                text = "取消导入",
                danger = true,
                onClick = onCancelImport,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
