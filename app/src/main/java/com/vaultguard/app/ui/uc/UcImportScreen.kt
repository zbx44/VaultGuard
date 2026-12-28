package com.vaultguard.app.ui.uc

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.vaultguard.app.core.uc.Aes128Key
import com.vaultguard.app.core.uc.SafDocuments
import com.vaultguard.app.core.uc.UcDocument
import com.vaultguard.app.core.uc.UcFormatDetector
import com.vaultguard.app.core.uc.UcInputKind
import com.vaultguard.app.core.uc.UcLocalScan
import com.vaultguard.app.ui.common.AppButton
import com.vaultguard.app.ui.common.AppOutlinedButton
import com.vaultguard.app.ui.common.LocalExternalLaunchNotifier
import com.vaultguard.app.ui.common.SectionCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导入 UC 视频页：
 * - 方式一（推荐）：SAF 选择包含 m3u8 + ts 分片的文件夹（标准 HLS / AES-128）；
 * - 方式二：选择单个可识别视频流文件（MP4 / TS / MKV 等，含 UC 导出的 .dat/.uc 若为明文流）；
 * - 可选标准 AES-128 密钥文件（16 字节原始密钥或 32 位十六进制文本）；
 * - 无法识别的私有加密格式会明确提示「请先从 UC 导出为 MP4 再导入」。
 */
@Composable
fun UcImportScreen(
    progress: String?,
    error: String?,
    onDismissError: () -> Unit,
    onStartSingle: (Uri, String, ByteArray?) -> Unit,
    onStartPlaylist: (treeUri: Uri, playlistUri: Uri, name: String, keyBytes: ByteArray?) -> Unit,
    onCancelImport: () -> Unit
) {
    val context = LocalContext.current
    val externalNotifier = LocalExternalLaunchNotifier.current
    var keyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var keyName by remember { mutableStateOf<String?>(null) }
    var treeUri by remember { mutableStateOf<Uri?>(null) }
    var m3u8Docs by remember { mutableStateOf<List<UcDocument>>(emptyList()) }
    var folderScanned by remember { mutableStateOf(false) }
    var localMessage by remember { mutableStateOf<String?>(null) }
    var scannedFiles by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(Unit) {
        // 自动扫描 UC 私有/下载目录仅作辅助提示（Android 11+ 通常不可读，失败不影响导入）
        scannedFiles = withContext(Dispatchers.IO) {
            runCatching { UcLocalScan.scan().map { it.name } }.getOrDefault(emptyList())
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            treeUri = uri
            val docs = runCatching { SafDocuments.listChildren(context, uri) }.getOrDefault(emptyList())
            m3u8Docs = docs.filter { it.name.endsWith(".m3u8", ignoreCase = true) }
            folderScanned = true
            if (m3u8Docs.isEmpty()) {
                localMessage = "所选文件夹中没有找到 .m3u8 索引文件。请选择包含 m3u8 与 ts 分片的文件夹，或改用「选择单个视频文件」。"
            }
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = SafDocuments.displayName(context, uri)
            val sniff = runCatching {
                val input = SafDocuments.openInput(context, uri) ?: return@runCatching null
                input.use { stream ->
                    val head = ByteArray(64)
                    var read = 0
                    while (read < head.size) {
                        val n = stream.read(head, read, head.size - read)
                        if (n < 0) break
                        read += n
                    }
                    UcFormatDetector.sniff(head.copyOf(read), name)
                }
            }.getOrNull()
            when (sniff) {
                UcInputKind.HLS_PLAYLIST -> localMessage =
                    "这是 m3u8 索引文件，需要和 ts 分片一起导入：请返回使用「选择文件夹（m3u8 + ts）」并选中它所在的文件夹。"
                UcInputKind.UNSUPPORTED -> localMessage = UcFormatDetector.guidance()
                else -> onStartSingle(uri, name, keyBytes)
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

        SectionCard(title = "方式一：选择文件夹（m3u8 + ts 分片）", subtitle = "推荐。在系统文件选择器中选中 UC 导出的分片所在文件夹。") {
            AppButton(
                text = "选择文件夹",
                icon = Icons.Rounded.FolderOpen,
                onClick = {
                    externalNotifier.onLaunch()
                    folderLauncher.launch(null)
                },
                enabled = progress == null,
                modifier = Modifier.fillMaxWidth()
            )
            if (treeUri != null && m3u8Docs.isNotEmpty()) {
                Text(
                    text = "该文件夹中找到以下 m3u8，点击开始导入：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                m3u8Docs.forEach { doc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = progress == null) {
                                treeUri?.let { onStartPlaylist(it, doc.uri, doc.name, keyBytes) }
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = doc.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else if (folderScanned && m3u8Docs.isEmpty()) {
                Text(
                    text = "未找到 .m3u8 索引文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        SectionCard(title = "方式二：单个视频文件", subtitle = "适用于 UC 导出为 MP4 的文件，或未加密的单个视频流。") {
            AppOutlinedButton(
                text = "选择单个视频文件",
                icon = Icons.Rounded.VideoLibrary,
                onClick = {
                    externalNotifier.onLaunch()
                    fileLauncher.launch(arrayOf("*/*"))
                },
                enabled = progress == null,
                modifier = Modifier.fillMaxWidth()
            )
        }

        SectionCard(title = "AES-128 密钥文件（可选）", subtitle = "仅当 m3u8 使用标准 AES-128 且密钥文件不在同一文件夹时需要手动选择。") {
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
                enabled = progress == null,
                modifier = Modifier.fillMaxWidth()
            )
            if (keyBytes != null) {
                TextButton(onClick = { keyBytes = null; keyName = null }) { Text("清除已选密钥") }
            }
        }

        if (progress != null) {
            SectionCard(title = "正在导入") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = progress,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
                AppOutlinedButton(
                    text = "取消导入",
                    danger = true,
                    onClick = onCancelImport,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        SectionCard(title = "自动扫描 UC 下载目录（仅辅助）", subtitle = "Android 11+ 不允许应用直接读取其他应用的下载目录，这里只作提示；实际导入请使用上方 SAF 选择器。") {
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
        AlertDialog(
            onDismissRequest = onDismissError,
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("无法导入", style = MaterialTheme.typography.titleLarge) },
            text = { Text(message, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = onDismissError) { Text("知道了") } }
        )
    }
}
