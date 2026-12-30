package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ToolDomain
import java.util.Locale

/**
 * 两阶段路由的第一阶段（v1.14.0）：按确定性规则把用户的话分到工具域
 * （account / media / note / file / rag），第二阶段（[ActionPlanner]）只带该域的工具、
 * 规则与示例生成一行指令，缩短提示词、减少 0.8B 小模型面对 12 个工具选错的概率。
 *
 * 规则选域的取舍：
 * - 只做零成本的规则判断，命中唯一最高分域才返回；无信号或并列第一返回 null，
 *   由 Planner 退化到单阶段全量提示词（不额外调用模型选域，避免多一次推理耗时与新的误判点）；
 * - 每个信号词按字数计分（短语比单词更具体，如“笔记里”3 分压过“笔记”2 分）；
 * - 只在措辞里出现明确域词（照片/笔记/文件/资料/密码…）时才路由，跨域或模糊说法一律交回单阶段。
 */
object DomainRouter {

    /** 各域强信号词（中文按包含匹配；英文词按小写包含匹配） */
    private val LEXICON: Map<ToolDomain, List<String>> = mapOf(
        ToolDomain.ACCOUNT to listOf(
            "账号", "帐号", "密码", "用户名", "登录名", "登陆名", "账户", "帐户",
            "网站", "网址", "平台", "登录", "登陆", "银行卡", "条目",
            "password", "account"
        ),
        ToolDomain.MEDIA to listOf(
            "照片", "图片", "视频", "相册", "媒体", "标签", "打标签", "标记", "缩略图", "拍",
            "photo", "video", "album", "tag"
        ),
        ToolDomain.NOTE to listOf(
            "笔记", "记一下", "帮我记", "记一条", "记下来", "记个", "写笔记", "新建笔记",
            "记录一下", "备忘", "note"
        ),
        ToolDomain.FILE to listOf(
            "文件", "文件夹", "文档", "目录", "改名", "重命名", "移动到", "移到", "挪到",
            "file", "folder", "rename"
        ),
        ToolDomain.RAG to listOf(
            "资料", "记过", "记的", "写过", "之前说", "之前写", "之前提", "笔记里", "记录里", "资料里",
            "问答", "rag"
        )
    )

    /**
     * 规则选域：返回唯一得分最高的域；没有任何信号或并列第一时返回 null
     * （调用方应退化到单阶段全量提示词）。
     */
    fun routeByRules(userText: String): ToolDomain? {
        val text = userText.trim()
        if (text.isEmpty()) return null
        val lowered = text.lowercase(Locale.ROOT)
        val scores = LEXICON.mapValues { (_, words) ->
            words.filter { lowered.contains(it) }.sumOf { it.length }
        }
        val top = scores.values.maxOrNull() ?: 0
        if (top <= 0) return null
        return scores.filterValues { it == top }.keys.singleOrNull()
    }
}
