package com.vaultguard.app.core.ai.tools

import com.vaultguard.app.core.ai.action.ActionArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTest {

    private val registry = ToolRegistry.createDefault()

    private fun invalid(tool: String, args: ActionArgs): String {
        val result = registry.validate(tool, args)
        assertTrue("期望校验失败：$result", result is ToolValidation.Invalid)
        return (result as ToolValidation.Invalid).message
    }

    private fun ok(tool: String, args: ActionArgs): ActionArgs {
        val result = registry.validate(tool, args)
        assertTrue("期望校验成功：$result", result is ToolValidation.Ok)
        return (result as ToolValidation.Ok).args
    }

    @Test
    fun defaultRegistryRegistersAllToolsIncludingNotesFilesAndPlannerExposesReadAndWriteTools() {
        assertEquals(
            setOf(
                "search_accounts", "search_media", "update_tags", "add_to_album", "trash_media", "create_account",
                "search_notes", "create_note", "update_note", "delete_note",
                "search_files", "rename_file", "move_file", "delete_file",
                "ask_vault"
            ),
            registry.all().map { it.name }.toSet()
        )
        assertEquals(
            setOf(
                "search_accounts", "search_media", "update_tags",
                "search_notes", "create_note", "update_note", "delete_note",
                "search_files", "rename_file", "move_file", "delete_file",
                "ask_vault"
            ),
            registry.plannerVisible().map { it.name }.toSet()
        )
        assertTrue(registry.spec("search_accounts")!!.readOnly)
        assertTrue(registry.spec("search_media")!!.readOnly)
        assertTrue(registry.spec("update_tags")!!.needConfirm)
        assertTrue(registry.spec("update_tags")!!.reversible)
        assertTrue(registry.spec("trash_media")!!.needConfirm)
        assertTrue(registry.spec("add_to_album")!!.needConfirm)
        assertTrue(registry.spec("create_account")!!.needConfirm)
        assertTrue(!registry.spec("create_account")!!.plannerVisible)
        assertEquals(ToolDomain.ACCOUNT, registry.spec("search_accounts")!!.domain)
        assertEquals(ToolDomain.ACCOUNT, registry.spec("create_account")!!.domain)
        assertEquals(ToolDomain.MEDIA, registry.spec("search_media")!!.domain)

        // 笔记域：search_notes 只读；create/update/delete 写操作必须确认且可恢复（删除进回收站）
        val searchNotes = registry.spec(ToolRegistry.TOOL_SEARCH_NOTES)!!
        assertEquals(ToolDomain.NOTE, searchNotes.domain)
        assertTrue(searchNotes.readOnly)
        assertFalse(searchNotes.needConfirm)
        assertTrue(searchNotes.plannerVisible)
        for (name in listOf(ToolRegistry.TOOL_CREATE_NOTE, ToolRegistry.TOOL_UPDATE_NOTE, ToolRegistry.TOOL_DELETE_NOTE)) {
            val spec = registry.spec(name)!!
            assertEquals(ToolDomain.NOTE, spec.domain)
            assertFalse(spec.readOnly)
            assertTrue(spec.needConfirm)
            assertTrue(spec.reversible)
            assertTrue(spec.plannerVisible)
        }

        // 文件域：search_files 只读；rename/move/delete 写操作必须确认且可恢复（删除进回收站）
        val searchFiles = registry.spec(ToolRegistry.TOOL_SEARCH_FILES)!!
        assertEquals(ToolDomain.FILE, searchFiles.domain)
        assertTrue(searchFiles.readOnly)
        assertFalse(searchFiles.needConfirm)
        assertTrue(searchFiles.plannerVisible)
        for (name in listOf(ToolRegistry.TOOL_RENAME_FILE, ToolRegistry.TOOL_MOVE_FILE, ToolRegistry.TOOL_DELETE_FILE)) {
            val spec = registry.spec(name)!!
            assertEquals(ToolDomain.FILE, spec.domain)
            assertFalse(spec.readOnly)
            assertTrue(spec.needConfirm)
            assertTrue(spec.reversible)
            assertTrue(spec.plannerVisible)
        }

        // 本地 RAG 域（v1.13）：ask_vault 只读，不需要确认，在规划阶段暴露
        val askVault = registry.spec(ToolRegistry.TOOL_ASK_VAULT)!!
        assertEquals(ToolDomain.RAG, askVault.domain)
        assertTrue(askVault.readOnly)
        assertFalse(askVault.needConfirm)
        assertTrue(askVault.plannerVisible)
        assertEquals(setOf("question", "limit"), askVault.argSchema.keys)
    }

    @Test
    fun rejectsUnknownTool() {
        assertTrue(invalid("drop_table", ActionArgs()).contains("未知工具"))
    }

    @Test
    fun onlyLowRiskReversibleWritesAreEligibleForAutoApprove() {
        val lowRiskWrites = registry.all()
            .filter { !it.readOnly && it.needConfirm && it.risk == ToolRisk.LOW }
            .map { it.name }
            .toSet()
        assertEquals(setOf("update_tags", "add_to_album", "rename_file"), lowRiskWrites)

        assertEquals(ToolRisk.MEDIUM, registry.spec("create_note")!!.risk)
        assertEquals(ToolRisk.MEDIUM, registry.spec("update_note")!!.risk)
        assertEquals(ToolRisk.MEDIUM, registry.spec("move_file")!!.risk)
        for (name in listOf("delete_note", "delete_file", "trash_media", "create_account")) {
            assertEquals("$name 必须为高风险（强制确认）", ToolRisk.HIGH, registry.spec(name)!!.risk)
        }
        // 只读工具不涉及确认，默认 LOW
        assertTrue(registry.all().filter { it.readOnly }.all { it.risk == ToolRisk.LOW })

        // 未显式标注的写工具默认 HIGH（保守，不可免确认）
        val defaultWrite = ToolSpec(
            name = "x_write",
            description = "写操作",
            domain = ToolDomain.NOTE,
            keywords = emptyList(),
            argSchema = emptyMap(),
            readOnly = false,
            needConfirm = true
        ) { _, _ -> error("测试不执行") }
        assertEquals(ToolRisk.HIGH, defaultWrite.risk)
    }

    @Test
    fun rejectsArgumentsOutsideToolSchema() {
        assertTrue(invalid("search_accounts", ActionArgs(query = "github", mediaType = "photo")).contains("不支持参数"))
        assertTrue(invalid("search_media", ActionArgs(tag = "旅行")).contains("不支持参数"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("a"), album = "x")).contains("不支持参数"))
    }

    @Test
    fun normalizesSearchAccountsDefaultsAndTrims() {
        val args = ok("search_accounts", ActionArgs(query = "  GitHub  ", tag = " 工作 "))
        assertEquals("GitHub", args.query)
        assertEquals("工作", args.tag)
        assertEquals(10, args.limit)
        // 模型把“密码/账号/查询语气词”混进 query 时剥离为非关键词，避免检索不到标题
        assertEquals("文档中台", ok("search_accounts", ActionArgs(query = "文档中台密码")).query)
        assertEquals("文档中台", ok("search_accounts", ActionArgs(query = "文档中台 账号密码")).query)
        assertEquals("文档中台", ok("search_accounts", ActionArgs(query = "帮我查一下文档中台的密码")).query)
        assertEquals(null, ok("search_accounts", ActionArgs(query = "密码")).query)
    }

    @Test
    fun validatesSearchMediaRanges() {
        assertTrue(invalid("search_media", ActionArgs(mediaType = "audio")).contains("mediaType"))
        assertTrue(invalid("search_media", ActionArgs(timeRange = "yesterday")).contains("timeRange"))
        assertTrue(invalid("search_media", ActionArgs(limit = 0)).contains("limit"))
        assertTrue(invalid("search_media", ActionArgs(limit = 51)).contains("limit"))
        val args = ok("search_media", ActionArgs())
        assertEquals("any", args.mediaType)
        assertEquals("all", args.timeRange)
        assertEquals(20, args.limit)
    }

    @Test
    fun validatesUpdateTagsConstraints() {
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = emptyList(), add = listOf("a"))).contains("mediaIds"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = listOf("m-1"))).contains("add"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("a"), remove = listOf("a"))).contains("不能既添加又删除"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = listOf("a/b"), add = listOf("x"))).contains("非法 ID"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = List(51) { "m-$it" }, add = listOf("x"))).contains("最多 50"))
        assertTrue(invalid("update_tags", ActionArgs(mediaIds = listOf("m-1"), add = listOf("x".repeat(21)))).contains("20"))
        val args = ok("update_tags", ActionArgs(mediaIds = listOf(" m-1 ", "m-2", "m-1"), add = listOf(" 旅行 ", "")))
        assertEquals(listOf("m-1", "m-2"), args.mediaIds)
        assertEquals(listOf("旅行"), args.add)
    }

    @Test
    fun validatesAlbumAndTrashTools() {
        assertTrue(invalid("add_to_album", ActionArgs(mediaIds = listOf("m-1"), album = "  ")).contains("album"))
        assertTrue(invalid("add_to_album", ActionArgs(mediaIds = emptyList(), album = "旅行")).contains("mediaIds"))
        assertTrue(invalid("trash_media", ActionArgs()).contains("mediaIds"))
        val albumArgs = ok("add_to_album", ActionArgs(mediaIds = listOf("m-1"), album = " 旅行 "))
        assertEquals("旅行", albumArgs.album)
    }

    @Test
    fun validatesCreateAccountTool() {
        assertTrue(invalid("create_account", ActionArgs()).contains("缺少"))
        assertTrue(invalid("create_account", ActionArgs(itemType = "otp", title = "x")).contains("itemType"))
        assertTrue(invalid("create_account", ActionArgs(itemType = "password", password = "x".repeat(201))).contains("password"))
        // 其他工具不接受条目字段
        assertTrue(invalid("search_accounts", ActionArgs(query = "x", title = "y")).contains("不支持参数"))

        val card = ok(
            "create_account",
            ActionArgs(itemType = "card", bankName = " 招商银行 ", cardNumber = " 6225 8800 1234 5678 ", cardHolder = " 张三 ")
        )
        assertEquals("card", card.itemType)
        assertEquals("招商银行银行卡", card.title)
        assertEquals("6225 8800 1234 5678", card.cardNumber)
        assertEquals("张三", card.cardHolder)

        val pwd = ok("create_account", ActionArgs(itemType = "password", title = " 微信 ", username = " wx_abc ", password = " p@ss "))
        assertEquals("password", pwd.itemType)
        assertEquals("微信", pwd.title)
        assertEquals(" p@ss ", pwd.password)

        val identity = ok("create_account", ActionArgs(itemType = "identity", realName = " 李四 ", idNumber = " 110101199001011234 "))
        assertEquals("identity", identity.itemType)
        assertEquals("李四 证件", identity.title)
        assertEquals("110101199001011234", identity.idNumber)
    }
}
