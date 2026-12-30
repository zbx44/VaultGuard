package com.vaultguard.app

import android.content.Context
import com.vaultguard.app.core.ai.AiBudgetState
import com.vaultguard.app.core.ai.ItemExtractor
import com.vaultguard.app.core.ai.LocalLlm
import com.vaultguard.app.core.ai.action.ActionLlm
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.chat.ChatEngine
import com.vaultguard.app.core.ai.tools.AuditLog
import com.vaultguard.app.core.ai.tools.RepositoryAuditLog
import com.vaultguard.app.core.ai.tools.RepositoryVaultService
import com.vaultguard.app.core.ai.tools.ToolExecutor
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.tools.VaultService
import com.vaultguard.app.core.ai.video.VideoIndexManager
import com.vaultguard.app.core.ai.video.VideoSegmentAnalyzer
import com.vaultguard.app.core.crypto.LegacyKeyCleanup
import com.vaultguard.app.core.crypto.VaultCryptoService
import com.vaultguard.app.core.rag.RagAnswerer
import com.vaultguard.app.core.storage.EncryptedMediaStore
import com.vaultguard.app.core.storage.ExportImportService
import com.vaultguard.app.core.storage.RepositoryVideoIndexStore
import com.vaultguard.app.core.storage.SettingsStore
import com.vaultguard.app.core.storage.VaultRepository
import com.vaultguard.app.core.storage.VaultStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** 手动依赖注入容器：后续新增功能模块或同步适配器时，只需在此注册 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    init {
        // 已取消指纹解锁：清理旧版本可能留在 Keystore 里的包装密钥
        LegacyKeyCleanup.deleteLegacyBiometricKey()
    }

    val crypto = VaultCryptoService()
    val store = VaultStore(appContext)
    val mediaStore = EncryptedMediaStore(appContext)
    val settings = SettingsStore(appContext)
    val exportImport = ExportImportService()
    val repository = VaultRepository(crypto, store, mediaStore, exportImport, settings)
    /** 本地多模态 AI（模型管理 + :llm 进程推理客户端） */
    val localLlm = LocalLlm(appContext)

    // ---------------- AI 原生交互（M1）：AI 与 UI 共用同一套门面 ----------------
    /** UI 与 AI 共用的存储门面；AI 工具只能通过它访问保险箱，不接触路径/密钥/加密参数 */
    val vaultService: VaultService = RepositoryVaultService(repository)
    /** 审计日志（vault/audit.enc.json，用 VMK 加密） */
    val auditLog: AuditLog = RepositoryAuditLog(repository)
    /** 本地 AI 运行时预算（来自加密保存的性能自检档案；不可用时 ActionPlanner 走规则兜底） */
    val aiRuntime = AiBudgetState()
    /** 本地 RAG 回答生成器：按当前预算档位限制生成长度；模型不可用或失败返回 null，由工具降级为摘录回答 */
    val ragAnswerer: RagAnswerer = RagAnswerer { prompt ->
        val budget = aiRuntime.budget
        if (!budget.available) {
            null
        } else {
            val maxTokens = (budget.maxTokens + RAG_ANSWER_EXTRA_TOKENS).coerceIn(RAG_ANSWER_MIN_TOKENS, RAG_ANSWER_MAX_TOKENS)
            runCatching { localLlm.generateText(prompt, maxTokens) }.getOrNull()
        }
    }
    val toolRegistry: ToolRegistry = ToolRegistry.createDefault(ragAnswerer)
    /** 低风险免确认（v1.14）：默认关闭，仅在设置中开启后对 LOW 风险写操作生效（审计记 auto_approve） */
    val toolExecutor: ToolExecutor = ToolExecutor(
        registry = toolRegistry,
        service = vaultService,
        audit = auditLog,
        autoApproveLowRisk = { settings.aiLowRiskAutoConfirm }
    )
    /** 图片 → 条目草稿的分步识别（先判意图类型，再按类型提取，账号可疑时补读） */
    val itemExtractor: ItemExtractor = ItemExtractor(
        analyze = { bytes, instruction, maxTokens -> localLlm.describeImage(bytes, instruction, maxTokens) },
        budget = { aiRuntime.budget }
    )
    val actionPlanner: ActionPlanner = ActionPlanner(
        llm = ActionLlm { prompt, maxTokens -> localLlm.generateText(prompt, maxTokens) },
        budgetProvider = { aiRuntime.budget }
    )
    val chatEngine: ChatEngine = ChatEngine(actionPlanner, toolExecutor)

    /** 视频 AI 索引后台任务（独立后台协程作用域，串行处理，不阻塞播放与 UI） */
    private val videoIndexScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val videoIndexManager: VideoIndexManager = VideoIndexManager(
        service = vaultService,
        store = RepositoryVideoIndexStore(repository),
        analyzer = VideoSegmentAnalyzer { jpeg, instruction, maxTokens ->
            localLlm.describeImage(jpeg, instruction, maxTokens)
        },
        modelVersion = { localLlm.modelKey() },
        scope = videoIndexScope,
        autoIndexEnabled = { settings.videoAutoIndex },
        tierProvider = { aiRuntime.budget.tier },
        applyVideoTags = { videoId, tags ->
            repository.updateMediaTags(listOf(videoId), tags, emptyList())
        }
    )

    private companion object {
        /** RAG 回答比一行指令略长：在规划预算上多给 32 token，并限制在 64~160 之间 */
        const val RAG_ANSWER_EXTRA_TOKENS = 32
        const val RAG_ANSWER_MIN_TOKENS = 64
        const val RAG_ANSWER_MAX_TOKENS = 160
    }
}
