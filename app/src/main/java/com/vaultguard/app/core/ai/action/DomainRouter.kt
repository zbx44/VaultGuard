package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.routing.VaultLexicon
import com.vaultguard.app.core.ai.tools.ToolDomain
import java.util.Locale

/**
 * 两阶段路由的第一阶段（v1.14.0，v1.19 接入统一词表）：
 * 按确定性规则把用户的话分到工具域（account / media / note / file / rag），
 * 第二阶段（[ActionPlanner]）只带该域的工具、规则与示例生成一行指令。
 *
 * 词表来自 [VaultLexicon.domainSignals]（与聊天入口 [com.vaultguard.app.core.ai.chat.ChatIntentRouter]、
 * 规则快路径 [RulePlanner] 共用同一份定义，避免三处词表重复或口径漂移）。
 * 规则选域的取舍：
 * - 只做零成本的规则判断，命中唯一最高分域才返回；无信号或并列第一返回 null，
 *   由 Planner 退化到单阶段全量提示词（不额外调用模型选域）；
 * - 每个信号词按字数计分（短语比单词更具体，如“笔记里”3 分压过“笔记”2 分）；
 * - 只在措辞里出现明确域词（照片/笔记/文件/资料/密码…）时才路由，跨域或模糊说法一律交回单阶段。
 */
object DomainRouter {

    /**
     * 规则选域：返回唯一得分最高的域；没有任何信号或并列第一时返回 null
     * （调用方应退化到单阶段全量提示词）。
     */
    fun routeByRules(userText: String): ToolDomain? {
        val text = userText.trim()
        if (text.isEmpty()) return null
        val lowered = text.lowercase(Locale.ROOT)
        val scores = VaultLexicon.domainSignals.mapValues { (_, words) ->
            words.filter { lowered.contains(it) }.sumOf { it.length }
        }
        val top = scores.values.maxOrNull() ?: 0
        if (top <= 0) return null
        return scores.filterValues { it == top }.keys.singleOrNull()
    }
}
