package com.vaultguard.app.core.ai.video

import com.vaultguard.app.core.ai.AiTier
import com.vaultguard.app.core.ai.tools.VaultService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 视频索引后台任务管理器（应用内单例，由 AppContainer 创建）：
 * - 串行处理排队视频：一次只跑一个 VideoIndexer，后台协程执行，不阻塞播放与 UI；
 * - 自动入队（导入后）受「导入后自动建视频索引」开关与 AI 自检档位控制：
 *   只有 HIGH / MEDIUM 才会自动排队，LOW / UNAVAILABLE 默认手动点「建索引」；
 * - 支持暂停/继续、取消（删除索引）、重新索引（restart 从 0s 重建）；
 * - 锁屏/自动锁定/退出时取消当前任务并把进度落成 PAUSED（pausedByUser=false），
 *   重新解锁后从断点继续，不重复已处理的帧；
 * - 索引完成（COMPLETED）时自动把聚合出的视频级标签写入视频正式标签，无需人工确认；用户仍可在播放页手动修改标签；
 */
class VideoIndexManager(
    private val service: VaultService,
    private val store: VideoIndexStore,
    private val analyzer: VideoSegmentAnalyzer,
    private val modelVersion: () -> String,
    private val scope: CoroutineScope,
    private val autoIndexEnabled: () -> Boolean,
    private val tierProvider: () -> AiTier,
    private val applyVideoTags: suspend (videoId: String, tags: List<String>) -> Int = { _, _ -> 0 },
    private val clock: () -> Long = System::currentTimeMillis,
    private val indexerFactory: (String) -> VideoIndexer = { version ->
        VideoIndexer(service, analyzer, store, version, clock = clock)
    }
) {
    private data class QueueItem(val videoId: String, val durationMs: Long, val restart: Boolean)

    private val _indexes = MutableStateFlow<Map<String, VideoSegmentIndex>>(emptyMap())
    /** 各视频当前索引状态与进度（内存视图；锁定后清空） */
    val indexes: StateFlow<Map<String, VideoSegmentIndex>> = _indexes.asStateFlow()

    private val queueMutex = Mutex()
    private val queue = ArrayDeque<QueueItem>()
    private val pausedByUser = mutableSetOf<String>()
    private val cancelled = mutableSetOf<String>()
    private var workerJob: Job? = null
    private var currentVideoId: String? = null
    private var locked = false

    /**
     * 会话代数（v1.17）：每次锁定/解锁递增。锁定时启动的异步收尾任务会记录当时的代数，
     * 若用户很快重新解锁导致代数变化，旧任务不再清空/覆盖新会话的内存索引状态
     * （修复「锁定瞬间解锁后已完成索引从界面消失、被迫重新索引」的偶发问题）。
     */
    @Volatile
    private var epoch = 0L

    /** 从加密存储读取全部索引同步到内存（解锁/刷新时调用） */
    fun refreshFromStore() {
        val token = epoch
        scope.launch {
            val all = runCatching { store.list() }.getOrDefault(emptyList())
            if (locked || token != epoch) return@launch
            _indexes.value = all.associateBy { it.videoId }
        }
    }

    /**
     * 导入视频后调用：开关打开且 AI 档位为 HIGH / MEDIUM 时自动排队，
     * 其余情况（低端档位/未自检/不可用、关闭开关）不自动创建任务，由用户在视频页手动建索引。
     */
    fun enqueueAfterImport(videoId: String, durationMs: Long) {
        if (locked) return
        if (!autoIndexEnabled()) return
        val tier = tierProvider()
        if (tier != AiTier.HIGH && tier != AiTier.MEDIUM) return
        enqueueInternal(videoId, durationMs, restart = false)
    }

    /** 手动建索引 / 继续（低端档位也允许，不受自动开关限制） */
    fun start(videoId: String, durationMs: Long) {
        if (locked) return
        pausedByUser.remove(videoId)
        cancelled.remove(videoId)
        enqueueInternal(videoId, durationMs, restart = false)
    }

    fun resume(videoId: String, durationMs: Long) = start(videoId, durationMs)

    /** 重新索引：丢弃旧片段从 0s 重建 */
    fun reindex(videoId: String, durationMs: Long) {
        if (locked) return
        pausedByUser.remove(videoId)
        cancelled.remove(videoId)
        enqueueInternal(videoId, durationMs, restart = true)
    }

    /** 用户主动暂停：保存进度并把 pausedByUser 置为 true（解锁后不会自动继续） */
    fun pause(videoId: String) {
        pausedByUser.add(videoId)
        scope.launch {
            queueMutex.withLock { queue.removeAll { it.videoId == videoId } }
            if (currentVideoId == videoId) {
                val job = workerJob
                job?.cancel()
                runCatching { job?.join() }
                ensureWorker()
            } else {
                markPaused(videoId, byUser = true)
            }
        }
    }

    /** 取消任务并删除加密索引，可重新建索引 */
    fun deleteIndex(videoId: String) {
        cancelled.add(videoId)
        pausedByUser.remove(videoId)
        scope.launch {
            queueMutex.withLock { queue.removeAll { it.videoId == videoId } }
            if (currentVideoId == videoId) {
                val job = workerJob
                job?.cancel()
                runCatching { job?.join() }
                ensureWorker()
            } else {
                runCatching { store.delete(videoId) }
                updateState(videoId, null)
            }
        }
    }

    /** 手动把视频级标签建议再写入一次视频正式标签（常规流程在索引完成时已自动写入） */
    suspend fun applySuggestions(videoId: String): Int {
        val index = _indexes.value[videoId] ?: runCatching { store.load(videoId) }.getOrNull() ?: return 0
        val tags = index.videoTagSuggestions
        if (tags.isEmpty()) return 0
        return applyVideoTags(videoId, tags)
    }

    /**
     * 锁屏 / 自动锁定 / 退出时调用（需在仓储锁定前调用，保证暂停状态能写入加密索引）：
     * 取消当前任务与队列，把正在处理的索引保存为 PAUSED（非用户暂停），清空内存任务；
     * 已处理的帧进度已写盘，下次解锁从断点继续。
     */
    fun onLocked() {
        locked = true
        epoch++
        val token = epoch
        val job = workerJob
        val current = currentVideoId
        workerJob = null
        currentVideoId = null
        // 内存视图同步清空（不经过异步协程，避免锁定后界面仍短暂残留索引内容）
        _indexes.value = emptyMap()
        job?.cancel()
        scope.launch {
            queueMutex.withLock { queue.clear() }
            if (current != null && job != null) runCatching { job.join() }
            // 已重新解锁：本次旧会话的收尾不再触碰新会话的状态
            if (token != epoch || !locked) return@launch
            if (current != null) markPaused(current, byUser = false, publish = false)
        }
    }

    /** 解锁后调用：加载索引状态并自动续跑未完成且非用户主动暂停的任务（从 processedUntilMs 继续） */
    fun onUnlocked() {
        locked = false
        epoch++
        val token = epoch
        scope.launch {
            val all = runCatching { store.list() }.getOrDefault(emptyList())
            if (locked || token != epoch) return@launch
            _indexes.value = all.associateBy { it.videoId }
            all.filter { it.isResumableAfterUnlock && it.videoId !in pausedByUser }
                .sortedBy { it.updatedAt }
                .forEach { enqueueInternal(it.videoId, it.durationMs, restart = false) }
            // 提示词/模型升级后，已完成的旧索引描述不再可信：自动开关打开且档位足够时后台重建；
            // 关闭自动或档位不足时保留旧索引，由视频 AI 分析弹窗提示用户手动点「重新分析」。
            val version = modelVersion()
            val promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            val autoAllowed = autoIndexEnabled() &&
                tierProvider().let { it == AiTier.HIGH || it == AiTier.MEDIUM }
            if (autoAllowed) {
                all.filter {
                    it.status == VideoIndexStatus.COMPLETED &&
                        !it.pausedByUser &&
                        it.isStale(version, promptVersion)
                }
                    .sortedBy { it.updatedAt }
                    .forEach { enqueueInternal(it.videoId, it.durationMs, restart = true) }
            }
        }
    }

    /** 仅清空内存视图（重新加载状态用） */
    fun clearMemory() {
        _indexes.value = emptyMap()
    }

    private fun enqueueInternal(videoId: String, durationMs: Long, restart: Boolean) {
        scope.launch {
            if (locked) return@launch
            val added = queueMutex.withLock {
                if (queue.any { it.videoId == videoId }) {
                    // 已在队列：重新索引时替换为 restart 项
                    if (restart) {
                        queue.removeAll { it.videoId == videoId }
                        queue.addLast(QueueItem(videoId, durationMs, restart = true))
                        true
                    } else {
                        false
                    }
                } else {
                    queue.addLast(QueueItem(videoId, durationMs, restart))
                    true
                }
            }
            if (!added) return@launch
            // 立即落盘排队状态，应用被杀后下次解锁仍可续跑
            val existing = runCatching { store.load(videoId) }.getOrNull()
            val version = modelVersion()
            val promptVersion = VideoSegmentPrompts.PROMPT_VERSION
            val queued = when {
                existing == null || restart -> VideoSegmentIndex(
                    videoId = videoId,
                    durationMs = durationMs.coerceAtLeast(0L),
                    frameIntervalMs = VideoIndexTimeline.FRAME_INTERVAL_MS,
                    status = VideoIndexStatus.QUEUED,
                    processedUntilMs = -1L,
                    modelVersion = version,
                    promptVersion = promptVersion,
                    pausedByUser = false,
                    updatedAt = clock()
                )
                else -> existing.copy(
                    durationMs = if (durationMs > 0L) durationMs else existing.durationMs,
                    status = VideoIndexStatus.QUEUED,
                    pausedByUser = false,
                    error = "",
                    updatedAt = clock()
                )
            }
            runCatching { store.save(queued) }
            updateState(videoId, queued)
            ensureWorker()
        }
    }

    private fun ensureWorker() {
        synchronized(this) {
            if (workerJob?.isActive == true) return
            workerJob = scope.launch {
                try {
                    while (!locked) {
                        val next = queueMutex.withLock { queue.removeFirstOrNull() } ?: break
                        if (next.videoId in cancelled) {
                            cancelled.remove(next.videoId)
                            runCatching { store.delete(next.videoId) }
                            updateState(next.videoId, null)
                            continue
                        }
                        if (next.videoId in pausedByUser) continue
                        process(next)
                    }
                } finally {
                    val interruptedId = currentVideoId
                    currentVideoId = null
                    if (interruptedId != null) {
                        withContext(NonCancellable) {
                            when {
                                interruptedId in cancelled -> {
                                    cancelled.remove(interruptedId)
                                    runCatching { store.delete(interruptedId) }
                                    updateState(interruptedId, null)
                                }
                                locked || interruptedId in pausedByUser -> markPaused(
                                    interruptedId,
                                    byUser = interruptedId in pausedByUser && !locked,
                                    publish = !locked
                                )
                            }
                        }
                    }
                    synchronized(this@VideoIndexManager) { workerJob = null }
                }
            }
        }
    }

    private suspend fun process(item: QueueItem) {
        currentVideoId = item.videoId
        val indexer = indexerFactory(modelVersion())
        try {
            val result = indexer.run(item.videoId, item.durationMs, restart = item.restart) { progress ->
                updateState(item.videoId, progress)
            }
            // 索引完成后自动把聚合出的视频标签写入正式标签，无需用户再确认（之后仍可手动修改）
            if (result.status == VideoIndexStatus.COMPLETED && result.videoTagSuggestions.isNotEmpty()) {
                runCatching { applyVideoTags(item.videoId, result.videoTagSuggestions) }
            }
            updateState(item.videoId, result)
            pausedByUser.remove(item.videoId)
            cancelled.remove(item.videoId)
        } catch (c: CancellationException) {
            // 暂停 / 锁定 / 删除索引：由 worker finally 统一收尾（保存 PAUSED 或删除索引）
            throw c
        } catch (t: Throwable) {
            val saved = runCatching { store.load(item.videoId) }.getOrNull()
                ?: VideoSegmentIndex(videoId = item.videoId, durationMs = item.durationMs)
            val paused = saved.copy(
                status = VideoIndexStatus.PAUSED,
                error = t.message?.take(120) ?: "索引中断，可继续",
                updatedAt = clock()
            )
            runCatching { store.save(paused) }
            updateState(item.videoId, paused)
        }
        currentVideoId = null
    }

    private suspend fun markPaused(videoId: String, byUser: Boolean, publish: Boolean = true) =
        withContext(NonCancellable) {
            val saved = runCatching { store.load(videoId) }.getOrNull() ?: return@withContext
            if (saved.status == VideoIndexStatus.COMPLETED || saved.status == VideoIndexStatus.FAILED) {
                if (publish) updateState(videoId, saved)
                return@withContext
            }
            val paused = saved.copy(
                status = VideoIndexStatus.PAUSED,
                pausedByUser = byUser,
                updatedAt = clock()
            )
            runCatching { store.save(paused) }
            if (publish) updateState(videoId, paused)
        }

    private fun updateState(videoId: String, index: VideoSegmentIndex?) {
        _indexes.value = if (index == null) _indexes.value - videoId else _indexes.value + (videoId to index)
    }
}
