package com.vaultguard.app.ui.files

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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaultguard.app.core.file.FileView
import com.vaultguard.app.core.file.FileViewKind
import com.vaultguard.app.ui.common.AiDigestCard
import com.vaultguard.app.ui.common.IconTile
import com.vaultguard.app.ui.common.PillBadge

/**
 * 应用内文件查看页（v1.15）：
 * - 纯文本 / Markdown / 代码类文本、HTML（已转纯文本）、Word(docx) / Excel(xlsx) / PowerPoint(pptx) 直接展示提取后的内容；
 * - 文本可长按选择复制；内容过长时只显示前一部分并提示下载查看完整内容；
 * - PDF、旧版二进制 Office、压缩包、安装包等提示“下载后用其他应用打开”；
 * - 右上角始终提供「下载」（通过系统文件选择器另存解密后的原文件）；
 * - v1.16：可查看的文件在正文上方展示「AI 摘要与标签」卡片，可生成 / 重新生成（本地模型，结果加密保存在文件清单）。
 */
@Composable
fun FilePreviewScreen(
    preview: FileView?,
    name: String,
    loading: Boolean,
    onDownload: () -> Unit,
    busy: Boolean = false,
    aiSummary: String = "",
    aiTags: List<String> = emptyList(),
    onGenerateDigest: () -> Unit = {}
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 10.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                if (name.isNotBlank()) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (preview != null) {
                        PillBadge(text = preview.kind.label)
                    }
                    if (preview?.truncated == true) {
                        PillBadge(text = "内容已截断")
                    }
                }
            }
            TextButton(onClick = onDownload) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text("下载")
            }
        }

        when {
            loading -> PreviewHint(
                title = "正在解密并提取内容…",
                message = "文件在本机解密，提取完成后即可查看，不会上传到任何服务器。",
                showProgress = true
            )

            preview == null -> PreviewHint(
                title = "找不到这个文件",
                message = "它可能已被移入回收站或删除。"
            )

            !preview.viewable -> PreviewHint(
                title = preview.message ?: "暂不支持直接查看",
                message = "文件仍加密保存在本机；点右上角「下载」可保存解密后的原文件，用其他应用打开。"
            )

            else -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                AiDigestCard(
                    summary = aiSummary,
                    tags = aiTags,
                    busy = busy,
                    canGenerate = !busy,
                    emptyHint = "还没有生成。点「生成」让本地模型阅读这个文件的内容，自动写出摘要和标签。",
                    onGenerate = onGenerateDigest,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                SelectionContainer {
                    Text(
                        text = preview.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = if (preview.kind == FileViewKind.TEXT || preview.kind == FileViewKind.MARKDOWN) {
                            FontFamily.Monospace
                        } else {
                            FontFamily.Default
                        },
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (preview.truncated) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "内容较长，仅显示前一部分；完整内容请下载后用其他应用查看。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun PreviewHint(title: String, message: String, showProgress: Boolean = false) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (showProgress) {
            CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(14.dp))
        } else {
            IconTile(
                icon = Icons.Rounded.Description,
                size = 52.dp,
                iconSize = 26.dp,
                container = MaterialTheme.colorScheme.surfaceVariant,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(12.dp))
        }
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
