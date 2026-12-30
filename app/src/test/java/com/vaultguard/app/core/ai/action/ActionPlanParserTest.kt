package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ArgType
import com.vaultguard.app.core.ai.tools.ToolDomain
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.tools.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPlanParserTest {

    private fun success(raw: String, registry: ToolRegistry = ToolRegistry.createDefault()): ActionPlan {
        val result = ActionPlanParser.parse(raw, registry)
        assertTrue("期望解析成功：$result", result is PlanParseResult.Success)
        return (result as PlanParseResult.Success).plan
    }

    private fun failure(raw: String, registry: ToolRegistry = ToolRegistry.createDefault()): String {
        val result = ActionPlanParser.parse(raw, registry)
        assertTrue("期望解析失败：$result", result is PlanParseResult.Failure)
        return (result as PlanParseResult.Failure).reason
    }

    private fun registryWith(spec: ToolSpec): ToolRegistry =
        ToolRegistry(ToolRegistry.createDefault().all() + spec)

    @Test
    fun parsesValidSearchMediaPlan() {
        val raw = """{"intent":"search_media","tool":"search_media","args":{"mediaType":"any","query":"身份证","timeRange":"last_week","limit":20},"confidence":0.82,"needConfirm":false}"""
        val plan = success(raw)
        assertEquals(Intent.SEARCH_MEDIA, plan.intent)
        assertEquals("search_media", plan.tool)
        assertEquals("any", plan.args.mediaType)
        assertEquals("身份证", plan.args.query)
        assertEquals("last_week", plan.args.timeRange)
        assertEquals(20, plan.args.limit)
        assertEquals(0.82, plan.confidence, 0.0001)
        assertEquals(false, plan.needConfirm)
    }

    @Test
    fun stripsMarkdownCodeFenceAndSurroundingText() {
        val raw = "好的，这是结果：\n```json\n{\"intent\":\"search_accounts\",\"tool\":\"search_accounts\",\"args\":{\"query\":\"GitHub\",\"limit\":5},\"confidence\":0.9,\"needConfirm\":false}\n```\n希望有帮助。"
        val plan = success(raw)
        assertEquals(Intent.SEARCH_ACCOUNTS, plan.intent)
        assertEquals("GitHub", plan.args.query)
        assertEquals(5, plan.args.limit)
    }

    @Test
    fun parsesUpdateTagsPlan() {
        val raw = """{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1024","m-2048"],"add":["旅行"],"remove":["风景"]},"confidence":0.77,"needConfirm":true}"""
        val plan = success(raw)
        assertEquals(Intent.UPDATE_TAGS, plan.intent)
        assertEquals(listOf("m-1024", "m-2048"), plan.args.mediaIds)
        assertEquals(listOf("旅行"), plan.args.add)
        assertEquals(listOf("风景"), plan.args.remove)
    }

    @Test
    fun acceptsUnknownIntentWithoutTool() {
        val plan = success("""{"intent":"unknown","tool":null,"args":{},"confidence":0.2,"needConfirm":false}""")
        assertEquals(Intent.UNKNOWN, plan.intent)
        assertNull(plan.tool)
        assertTrue(plan.args.summary() == "-")
    }

    @Test
    fun rejectsInvalidJson() {
        val reason = failure("{not a json")
        assertTrue(reason.isNotBlank())
        assertTrue(failure("完全不是 JSON") .isNotBlank())
    }

    @Test
    fun rejectsUnknownTool() {
        val reason = failure("""{"intent":"search_accounts","tool":"delete_everything","args":{},"confidence":0.9,"needConfirm":false}""")
        assertTrue(reason.contains("未知工具"))
    }

    @Test
    fun rejectsTopLevelSecretField() {
        val reason = failure("""{"intent":"search_accounts","tool":"search_accounts","args":{"query":"github"},"confidence":0.9,"password":"abc"}""")
        assertTrue(reason.contains("不允许的字段"))
    }

    @Test
    fun rejectsPathOrKeyArguments() {
        val pathArg = failure("""{"intent":"search_accounts","tool":"search_accounts","args":{"query":"x","path":"/data/data/vault"},"confidence":0.9,"needConfirm":false}""")
        assertTrue(pathArg.contains("不允许的参数"))
        val keyArg = failure("""{"intent":"search_media","tool":"search_media","args":{"query":"x","apiKey":"123"},"confidence":0.9,"needConfirm":false}""")
        assertTrue(keyArg.contains("不允许的参数"))
        val pathValue = failure("""{"intent":"search_accounts","tool":"search_accounts","args":{"query":"/storage/emulated/0/DCIM"},"confidence":0.9,"needConfirm":false}""")
        assertTrue(pathValue.contains("路径"))
        val contentUri = failure("""{"intent":"search_media","tool":"search_media","args":{"query":"content://media/external/1"},"confidence":0.9,"needConfirm":false}""")
        assertTrue(contentUri.contains("路径"))
    }

    @Test
    fun rejectsIntentToolMismatch() {
        val reason = failure("""{"intent":"search_accounts","tool":"search_media","args":{"mediaType":"photo"},"confidence":0.9,"needConfirm":false}""")
        assertTrue(reason.contains("不一致"))
    }

    @Test
    fun rejectsOutOfRangeOrWrongTypedFields() {
        assertTrue(failure("""{"intent":"search_media","tool":"search_media","args":{"mediaType":"audio"},"confidence":0.9,"needConfirm":false}""").contains("mediaType"))
        assertTrue(failure("""{"intent":"search_media","tool":"search_media","args":{"timeRange":"yesterday"},"confidence":0.9,"needConfirm":false}""").contains("timeRange"))
        assertTrue(failure("""{"intent":"search_accounts","tool":"search_accounts","args":{"limit":999},"confidence":0.9,"needConfirm":false}""").contains("limit"))
        assertTrue(failure("""{"intent":"search_accounts","tool":"search_accounts","args":{"query":123},"confidence":0.9,"needConfirm":false}""").contains("query"))
        assertTrue(failure("""{"intent":"search_accounts","tool":"search_accounts","args":{},"confidence":"high","needConfirm":false}""").contains("confidence"))
        assertTrue(failure("""{"intent":"search_accounts","tool":"search_accounts","args":{},"confidence":0.9,"needConfirm":"yes"}""").contains("needConfirm"))
    }

    @Test
    fun rejectsUpdateTagsWithoutIdsOrChanges() {
        assertTrue(failure("""{"intent":"update_tags","tool":"update_tags","args":{"add":["旅行"]},"confidence":0.9,"needConfirm":true}""").contains("mediaIds"))
        assertTrue(failure("""{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1"]},"confidence":0.9,"needConfirm":true}""").contains("add"))
        assertTrue(failure("""{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["/data/x"],"add":["a"]},"confidence":0.9,"needConfirm":true}""").contains("mediaIds"))
    }

    @Test
    fun parsesCompactOneLineInstructions() {
        val account = success("search_accounts|query=文档中台")
        assertEquals(Intent.SEARCH_ACCOUNTS, account.intent)
        assertEquals("search_accounts", account.tool)
        assertEquals("文档中台", account.args.query)
        assertEquals(0.9, account.confidence, 0.0001)

        // 带“输出：”前缀、去掉多余空白与末句号也能解析
        val media = success("输出：search_media | mediaType=photo | query=身份证 | timeRange=last_week。")
        assertEquals(Intent.SEARCH_MEDIA, media.intent)
        assertEquals("photo", media.args.mediaType)
        assertEquals("身份证", media.args.query)
        assertEquals("last_week", media.args.timeRange)

        val tags = success("update_tags|mediaIds=m-1,m-2|add=旅行,出差|remove=风景")
        assertEquals(Intent.UPDATE_TAGS, tags.intent)
        assertEquals(listOf("m-1", "m-2"), tags.args.mediaIds)
        assertEquals(listOf("旅行", "出差"), tags.args.add)
        assertEquals(listOf("风景"), tags.args.remove)
    }

    @Test
    fun parsesCompactUnknownAndSkipsExampleLines() {
        val unknown = success("unknown")
        assertEquals(Intent.UNKNOWN, unknown.intent)
        assertNull(unknown.tool)

        val withNoise = success("用户：帮我找照片\n输出：search_media|mediaType=video|query=旅行")
        assertEquals("search_media", withNoise.tool)
        assertEquals("video", withNoise.args.mediaType)
        assertEquals("旅行", withNoise.args.query)
    }

    @Test
    fun rejectsInvalidCompactInstructions() {
        assertTrue(failure("search_accounts|query").isNotBlank())
        assertTrue(failure("search_accounts|password=abc").isNotBlank())
        assertTrue(failure("search_media|mediaType=audio").isNotBlank())
        assertTrue(failure("update_tags|add=旅行").isNotBlank())
        assertTrue(failure("drop_table|query=x").isNotBlank())
    }

    @Test
    fun missingConfidenceInJsonDefaultsToConfident() {
        val plan = success("""{"tool":"search_accounts","args":{"query":"文档中台"}}""")
        assertEquals("search_accounts", plan.tool)
        assertEquals(Intent.SEARCH_ACCOUNTS, plan.intent)
        assertEquals(0.9, plan.confidence, 0.0001)
    }

    @Test
    fun parsesNewDomainToolFromRegistryWithoutParserChanges() {
        val renameFile = ToolSpec(
            name = "rename_file",
            description = "重命名文件（写操作，必须用户确认后执行）",
            domain = ToolDomain.FILE,
            keywords = listOf("重命名", "文件"),
            argSchema = mapOf("fileId" to ArgType.STRING, "fileName" to ArgType.STRING),
            readOnly = false,
            needConfirm = true,
            requiredArgs = listOf("fileId")
        ) { _, _ -> error("测试不执行") }
        val registry = registryWith(renameFile)

        // 参数名含 file 不再被一律拒绝，合法性由 ToolSpec.argSchema 白名单决定
        val compact = success("rename_file|fileId=f-1|fileName=年度总结.pdf", registry)
        assertEquals("rename_file", compact.tool)
        assertEquals(Intent.ofTool("rename_file"), compact.intent)
        assertEquals("f-1", compact.args.text("fileId"))
        assertEquals("年度总结.pdf", compact.args.text("fileName"))

        val json = success(
            """{"tool":"rename_file","args":{"fileId":"f-1","fileName":"年度总结.pdf"}}""",
            registry
        )
        assertEquals("年度总结.pdf", json.args.text("fileName"))

        // 未登记在 schema 的路径参数仍被拒绝
        val pathReason = failure("""{"tool":"rename_file","args":{"fileId":"f-1","path":"/data/data/vault"}}""", registry)
        assertTrue(pathReason.contains("不允许的参数"))
        // 缺少必填参数
        assertTrue(failure("rename_file|fileName=a.pdf", registry).isNotBlank())
        // 默认注册表没有该工具
        assertTrue(failure("rename_file|fileId=f-1").contains("没有找到"))
    }

    @Test
    fun longTextArgUsesSpecLimitAndStaysOutOfAuditSummary() {
        val createNote = ToolSpec(
            name = "create_memo",
            description = "新建一条加密笔记（写操作，必须用户确认后执行）",
            domain = ToolDomain.NOTE,
            keywords = listOf("笔记", "记录"),
            argSchema = mapOf("title" to ArgType.STRING, "content" to ArgType.STRING),
            readOnly = false,
            needConfirm = true,
            argMaxLengths = mapOf("title" to 80, "content" to 5000),
            allowPathLikeArgs = setOf("content"),
            requiredArgs = listOf("title")
        ) { _, _ -> error("测试不执行") }
        val registry = registryWith(createNote)

        val longContent = "这是一段很长的笔记正文，".repeat(20) + "见 content://demo/notes/1"
        val plan = success("create_memo|title=旅行计划|content=$longContent", registry)
        assertEquals("旅行计划", plan.args.text("title"))
        assertEquals(longContent, plan.args.text("content"))

        // 正文不进审计摘要（即使未在 ToolSpec 单独配置，content 也属于默认敏感名）
        val summary = plan.args.summary(createNote.auditExcludedArgs)
        assertTrue(summary.contains("title=旅行计划"))
        assertFalse(summary.contains("这是一段很长的笔记正文"))

        // 超过 spec 上限被拒绝；普通工具默认 60 字上限仍生效
        assertTrue(failure("create_memo|title=旅行计划|content=${"字".repeat(5001)}", registry).isNotBlank())
        assertTrue(failure("search_accounts|query=${"长".repeat(61)}").isNotBlank())
        // 未在 allowPathLikeArgs 登记的文本仍拒绝本机路径（title 未登记，content 已登记）
        assertTrue(failure("""{"tool":"create_memo","args":{"title":"/storage/emulated/0/a","content":"正文"}}""", registry).contains("路径"))
    }

    @Test
    fun nonPlannerVisibleRegisteredToolCannotBePlannedByModel() {
        val registry = ToolRegistry.createDefault()
        assertTrue(failure("trash_media|mediaIds=m-1", registry).isNotBlank())
        assertTrue(failure("""{"tool":"trash_media","args":{"mediaIds":["m-1"]}}""", registry).contains("未知工具"))
        assertFalse(ActionPlanParser.allowedTools(registry).containsKey("trash_media"))
    }
}
