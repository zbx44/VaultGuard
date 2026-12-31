package com.vaultguard.app.ui.media

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.vaultguard.app.core.ai.video.VideoSegmentIndex
import com.vaultguard.app.core.model.MediaEntry
import com.vaultguard.app.core.model.MediaSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 应用内加密视频播放页：
 *  - ExoPlayer 通过 VideoDataSource 直接读取分块密文并按需解密，不产生明文临时文件；
 *  - 支持播放/暂停、拖动进度、时间显示（PlayerView 内置控制条）、0.5×～5× 倍速（含 5 倍速）与全屏横屏；
 *  - 右下角设置（替换系统控制条默认齿轮）提供「查看 AI 分析」与「查看标签」（可修改标签）；
 *    播放速度由页面顶部倍速下拉选择，设置里不重复放置；
 *  - AI 分析弹窗以时间轴卡片展示每 60 秒抽帧得到的画面描述与标签，点击时间点可 seek 到对应位置；
 *  - 顶栏「下载」把视频解密后保存到系统媒体库 Movies/私语（流式写入，不落临时明文文件）；
 *  - 切到后台自动暂停；离开页面或保险箱锁定时释放播放器、清空内存缓冲。
 */
@UnstableApi
@Composable
fun VideoPlayerScreen(
    entry: MediaEntry,
    dataSourceFactory: DataSource.Factory,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onBack: () -> Unit,
    onAddToAlbum: () -> Unit,
    onTrash: () -> Unit,
    /** 下载：把加密视频解密后保存到系统媒体库 Movies/私语（v1.15） */
    onDownload: () -> Unit = {},
    onMessage: (String) -> Unit,
    /** 起始播放位置（毫秒）：从视频搜索结果/详情命中时间点跳转时 seek 到对应位置 */
    startPositionMs: Long = 0L,
    /** 该视频的加密 AI 索引内存视图（锁定时为空，自动随索引进度更新） */
    videoIndex: VideoSegmentIndex? = null,
    /** 本地 AI 当前是否可用（不可用时「开始 AI 分析」按钮禁用） */
    aiAvailable: Boolean = true,
    onStartIndex: () -> Unit = {},
    onPauseIndex: () -> Unit = {},
    onReindex: () -> Unit = {},
    /** 保存用户在「查看标签」里修改后的视频标签 */
    onUpdateTags: (List<String>) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var playbackSpeed by rememberSaveable(entry.id) { mutableStateOf(1f) }
    var speedMenuExpanded by remember { mutableStateOf(false) }
    var settingsDialogOpen by remember(entry.id) { mutableStateOf(false) }
    var aiAnalysisDialogOpen by remember(entry.id) { mutableStateOf(false) }
    var tagsDialogOpen by remember(entry.id) { mutableStateOf(false) }
    var currentPositionMs by remember(entry.id) { mutableLongStateOf(0L) }
    val exoPlayer = remember(entry.id) {
        ExoPlayer.Builder(context).build().apply {
            val source = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri("siyu-video://${entry.id}"))
            setMediaSource(source)
            if (startPositionMs > 0L) seekTo(startPositionMs.coerceAtLeast(0L))
            setPlaybackSpeed(playbackSpeed)
            prepare()
            playWhenReady = true
        }
    }

    // 同一视频切换到命中时间点时 seek 到目标位置
    LaunchedEffect(entry.id, startPositionMs) {
        if (startPositionMs > 0L) exoPlayer.seekTo(startPositionMs.coerceAtLeast(0L))
    }

    // 倍速只影响播放速率（音调保持不变）；切换条目时重置回 1×
    LaunchedEffect(playbackSpeed, exoPlayer) {
        exoPlayer.setPlaybackSpeed(playbackSpeed)
    }

    // AI 分析弹窗打开时定期读取播放位置，用于高亮当前播放到的时间点片段
    LaunchedEffect(aiAnalysisDialogOpen, exoPlayer) {
        while (aiAnalysisDialogOpen) {
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(500L)
        }
    }

    // 点击右下角齿轮（替换 PlayerView 默认设置弹窗）打开自定义播放设置
    fun bindSettingsButton(view: PlayerView) {
        view.findViewById<View?>(androidx.media3.ui.R.id.exo_settings)?.setOnClickListener {
            settingsDialogOpen = true
        }
    }

    DisposableEffect(entry.id) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                onMessage("无法播放该视频（${error.errorCodeName}），可能是格式不支持或文件已损坏")
            }
        }
        exoPlayer.addListener(listener)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) exoPlayer.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    // 全屏：横屏 + 隐藏系统栏；退出或离开页面时恢复
    DisposableEffect(fullscreen) {
        val activity = context as? Activity
        if (activity != null) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (fullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (activity != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    keepScreenOn = true
                    setBackgroundColor(android.graphics.Color.BLACK)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    bindSettingsButton(this)
                }
            },
            update = { view ->
                view.player = exoPlayer
                bindSettingsButton(view)
            },
            modifier = Modifier.fillMaxSize()
        )

        // 顶部操作条：返回、文件名、全屏切换
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.32f))
                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    if (entry.durationMs > 0) add(formatDuration(entry.durationMs))
                    add("来源：${MediaSource.label(entry.source, entry.name)}")
                    if (entry.album.isNotBlank()) add("相册：${entry.album}")
                    if (entry.tags.isNotEmpty()) add("标签：${entry.tags.joinToString("、")}")
                }.joinToString(" · ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // 倍速选择：1× 正常，最高 5×
            Box {
                TextButton(onClick = { speedMenuExpanded = true }) {
                    Text(
                        text = formatPlaybackSpeed(playbackSpeed),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White
                    )
                }
                DropdownMenu(
                    expanded = speedMenuExpanded,
                    onDismissRequest = { speedMenuExpanded = false }
                ) {
                    PLAYBACK_SPEEDS.forEach { speed ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (speed == 1f) "${formatPlaybackSpeed(speed)}（正常）"
                                    else formatPlaybackSpeed(speed)
                                )
                            },
                            onClick = {
                                playbackSpeed = speed
                                exoPlayer.setPlaybackSpeed(speed)
                                speedMenuExpanded = false
                            },
                            trailingIcon = if (playbackSpeed == speed) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "当前倍速"
                                    )
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
            IconButton(onClick = onDownload) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "下载视频到相册",
                    tint = Color.White
                )
            }
            IconButton(onClick = onAddToAlbum) {
                Icon(
                    imageVector = Icons.Rounded.CreateNewFolder,
                    contentDescription = "加入相册",
                    tint = Color.White
                )
            }
            IconButton(onClick = onTrash) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "移入回收站",
                    tint = Color.White
                )
            }
            IconButton(onClick = onToggleFullscreen) {
                Icon(
                    imageVector = if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (fullscreen) "退出全屏" else "全屏",
                    tint = Color.White
                )
            }
        }
    }

    if (settingsDialogOpen) {
        VideoPlayerSettingsDialog(
            tags = entry.tags,
            index = videoIndex,
            onOpenAiAnalysis = { aiAnalysisDialogOpen = true },
            onOpenTags = { tagsDialogOpen = true },
            onDismiss = { settingsDialogOpen = false }
        )
    }

    if (tagsDialogOpen) {
        VideoTagsDialog(
            entryName = entry.name,
            tags = entry.tags,
            onSave = { newTags ->
                tagsDialogOpen = false
                onUpdateTags(newTags)
            },
            onDismiss = { tagsDialogOpen = false }
        )
    }

    if (aiAnalysisDialogOpen) {
        VideoAiAnalysisDialog(
            entryName = entry.name,
            videoTags = entry.tags,
            index = videoIndex,
            currentMs = currentPositionMs,
            aiAvailable = aiAvailable,
            onStart = onStartIndex,
            onPause = onPauseIndex,
            onReindex = onReindex,
            onSeek = { tMs ->
                exoPlayer.seekTo(tMs.coerceAtLeast(0L))
                exoPlayer.playWhenReady = true
                aiAnalysisDialogOpen = false
                onMessage("已跳转到 ${formatDuration(tMs)} 的画面")
            },
            onDismiss = { aiAnalysisDialogOpen = false }
        )
    }
}
