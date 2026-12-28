package com.vaultguard.app.core.ai.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPlanParserTest {

    private fun success(raw: String): ActionPlan {
        val result = ActionPlanParser.parse(raw)
        assertTrue("期望解析成功：$result", result is PlanParseResult.Success)
        return (result as PlanParseResult.Success).plan
    }

    private fun failure(raw: String): String {
        val result = ActionPlanParser.parse(raw)
        assertTrue("期望解析失败：$result", result is PlanParseResult.Failure)
        return (result as PlanParseResult.Failure).reason
    }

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
}
