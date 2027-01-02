package com.vaultguard.app.core.ai.chat

import com.vaultguard.app.core.ai.routing.VaultLexicon
import java.util.Locale

/**
 * 主聊天入口的规则路由（v1.17，v1.19 接入统一词表并收紧误报）：
 * 先判断用户这句话是不是在操作/查询保险箱里的内容（个人信息、相册、视频、文件、笔记、资料等）。
 * - 命中 → 走现有 ActionPlanner → ToolExecutor 流程（查找/新增/删除/更新，写操作仍出确认卡）；
 * - 未命中 → 直接交给本地大模型自由对话（不限制话题，携带前 3 次对话上下文），不经过规划器，
 *   避免「先等一次规划、判 unknown 后再等一次自由生成」的双重模型等待。
 *
 * 词表全部来自 [VaultLexicon]（与 DomainRouter、RulePlanner 共用同一份定义）。判定顺序：
 * 1. 特殊触发短语（记笔记、我记过/我之前记…等）→ 直接是；
 * 2. 短查询后缀（≤24 字且以「密码/账号/卡号…」结尾）→ 直接是；
 * 3. 必须含资产名词，且：
 *    - 含明确动作词（找/查/删除/修改/加…）→ 是；
 *    - 只含弱疑问词（是什么/是多少/在哪/哪些/有多少）时，需查询后缀紧邻疑问词（如「账号是什么」）
 *      或句中带「我的」，避免「密码学是什么」「文件是什么」这类知识问题被误判。
 * 4. 匹配前遮蔽「密码学/文件系统/加密」等非保险箱复合词，避免其中的资产词或动作字造成误报。
 */
object ChatIntentRouter {

    private const val MASK = "□"

    fun isVaultOperation(raw: String): Boolean {
        val text = raw.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return false

        // 1. 记笔记、回忆笔记/资料等短语
        if (VaultLexicon.specialTriggers.any { text.contains(it) }) return true

        // 2. 省略动词的短查询（「文档中台密码」「我的 GitHub 账号」）
        if (text.length <= 24 && VaultLexicon.querySuffixes.any { text.endsWith(it) }) return true

        // 3. 资产名词（先遮蔽「密码学」这类非保险箱复合词）
        val objectText = mask(text, VaultLexicon.objectCompoundExclusions)
        if (VaultLexicon.vaultObjects.none { objectText.contains(it) }) return false
        if (text.contains("笔记") && text.contains("写")) return true

        // 4. 明确动作（先遮蔽「加密」等含动作字的普通词）
        val actionText = mask(text, VaultLexicon.actionCompoundExclusions)
        if (VaultLexicon.strongActions.any { actionText.contains(it) }) return true

        // 5. 弱疑问词：需查询后缀紧邻疑问词，或带「我的」
        if (VaultLexicon.questionWords.any { actionText.contains(it) }) {
            val suffixQuestion = VaultLexicon.querySuffixes.any { suffix ->
                VaultLexicon.questionWords.any { word -> objectText.contains(suffix + word) }
            }
            if (suffixQuestion) return true
            if (actionText.contains("我的") || actionText.contains("我们的")) return true
        }
        return false
    }

    private fun mask(text: String, exclusions: List<String>): String {
        var out = text
        for (word in exclusions) out = out.replace(word, MASK)
        return out
    }
}
