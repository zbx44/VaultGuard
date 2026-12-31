package com.vaultguard.app.core.ai.chat

import com.vaultguard.app.core.ai.action.ActionLlm
import com.vaultguard.app.core.ai.action.ActionPlanner
import com.vaultguard.app.core.ai.tools.AccountCard
import com.vaultguard.app.core.ai.tools.AccountField
import com.vaultguard.app.core.ai.tools.AuditActor
import com.vaultguard.app.core.ai.tools.AuditEntry
import com.vaultguard.app.core.ai.tools.FakeVaultService
import com.vaultguard.app.core.ai.tools.InMemoryAuditLog
import com.vaultguard.app.core.ai.tools.MediaSummary
import com.vaultguard.app.core.ai.tools.ResultCardData
import com.vaultguard.app.core.ai.tools.ToolExecutor
import com.vaultguard.app.core.ai.tools.ToolRegistry
import com.vaultguard.app.core.ai.action.ActionArgs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatEngineTest {

    private val password = "T0pSecret!Pass"

    private class ScriptedLlm(private val outputs: MutableList<String>) : ActionLlm {
        override suspend fun generate(prompt: String, maxTokens: Int): String =
            if (outputs.isEmpty()) error("本地模型尚未导入") else outputs.removeAt(0)
    }

    private fun setup(
        vararg outputs: String,
        autoApproveLowRisk: Boolean = false
    ): Triple<ChatEngine, FakeVaultService, InMemoryAuditLog> {
        val service = FakeVaultService().apply {
            accounts.add(
                AccountCard(
                    id = "item-1",
                    typeLabel = "账号密码",
                    title = "GitHub",
                    subtitle = "octocat",
                    fields = listOf(
                        AccountField("用户名", "octocat"),
                        AccountField("密码", password, secret = true)
                    ),
                    tags = listOf("工作")
                )
            )
            media.add(MediaSummary(id = "m-1", name = "身份证.jpg", isVideo = false, tags = listOf("证件")))
        }
        val audit = InMemoryAuditLog()
        val executor = ToolExecutor(
            ToolRegistry.createDefault(),
            service,
            audit,
            autoApproveLowRisk = { autoApproveLowRisk }
        )
        val engine = ChatEngine(ActionPlanner(ScriptedLlm(outputs.toMutableList())), executor)
        return Triple(engine, service, audit)
    }

    @Test
    fun accountQueryReturnsCardWithFullFieldsButTextHasNoPassword() = runTest {
        val (engine, _, audit) = setup(
            """{"intent":"search_accounts","tool":"search_accounts","args":{"query":"GitHub"},"confidence":0.92,"needConfirm":false}"""
        )
        val turn = engine.handle("找 GitHub 账号")
        assertEquals(ChatTurnKind.REPLY, turn.kind)
        val card = turn.cards.single() as ResultCardData.Accounts
        val account = card.accounts.single()
        assertEquals(password, account.fields.first { it.label == "密码" }.value)
        assertFalse(turn.text.contains(password))
        assertTrue(turn.text.contains("卡片"))
        val entry = audit.recent(1).first()
        assertEquals(AuditActor.AI, entry.actor)
        assertEquals("search_accounts", entry.tool)
        assertFalse(entry.argsSummary.contains(password))
    }

    @Test
    fun mediaQueryReturnsMediaCard() = runTest {
        val (engine, _, _) = setup(
            """{"intent":"search_media","tool":"search_media","args":{"mediaType":"photo","query":"身份证"},"confidence":0.88,"needConfirm":false}"""
        )
        val turn = engine.handle("找身份证照片")
        assertEquals(ChatTurnKind.REPLY, turn.kind)
        val card = turn.cards.single() as ResultCardData.Media
        assertEquals(listOf("m-1"), card.items.map { it.id })
    }

    @Test
    fun tagFlowPlanThenConfirmCardThenExecuteThenAudit() = runTest {
        val (engine, service, audit) = setup(
            """{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1"],"add":["旅行"]},"confidence":0.85,"needConfirm":false}"""
        )
        val turn = engine.handle("给身份证照片加旅行标签")
        assertEquals(ChatTurnKind.CONFIRM, turn.kind)
        val pending = turn.pending
        assertNotNull(pending)
        assertTrue(turn.cards.isEmpty())
        // 未确认前绝不执行
        assertTrue(service.updateTagsCalls.isEmpty())
        assertEquals(listOf("证件"), service.media.first().tags)
        assertEquals("prepare", audit.recent(1).first().action)

        val done = engine.confirm(pending!!.confirmationId)
        assertEquals(ChatTurnKind.EXECUTED, done.kind)
        val writeDone = done.cards.single() as ResultCardData.WriteDone
        assertEquals(1, writeDone.changed)
        assertEquals(1, service.updateTagsCalls.size)
        assertEquals(listOf("证件", "旅行"), service.media.first().tags)
        val latest = audit.recent(5)
        assertEquals("confirm", latest.first().action)
        assertEquals(AuditActor.MANUAL, latest.first().actor)
        assertEquals("ok", latest.first().result)
        assertEquals(2, latest.size)
    }

    @Test
    fun cancelConfirmCardDoesNotModifyAnything() = runTest {
        val (engine, service, audit) = setup(
            """{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1"],"add":["旅行"]},"confidence":0.8,"needConfirm":true}"""
        )
        val turn = engine.handle("给照片加标签")
        val pending = turn.pending!!
        val cancelled = engine.cancel(pending.confirmationId)
        assertEquals(ChatTurnKind.REPLY, cancelled.kind)
        assertTrue(service.updateTagsCalls.isEmpty())
        val actions = audit.recent(10).map { it.action to it.result }
        assertTrue(actions.contains("cancel" to "cancelled"))

        val late = engine.confirm(pending.confirmationId)
        assertEquals(ChatTurnKind.ERROR, late.kind)
        assertTrue(service.updateTagsCalls.isEmpty())
    }

    @Test
    fun prepareActionFromCardOnlyCreatesConfirmCard() = runTest {
        val (engine, service, _) = setup()
        val confirm = engine.prepareAction(
            "add_to_album",
            ActionArgs(mediaIds = listOf("m-1"), album = "证件"),
            AuditActor.AI
        )
        assertEquals(ChatTurnKind.CONFIRM, confirm.kind)
        assertTrue(service.albumCalls.isEmpty())
        val done = engine.confirm(confirm.pending!!.confirmationId)
        assertEquals(ChatTurnKind.EXECUTED, done.kind)
        assertEquals("证件", service.media.first().album)
    }

    @Test
    fun lowConfidenceProducesClarifyTurn() = runTest {
        val (engine, _, _) = setup(
            """{"intent":"search_media","tool":"search_media","args":{},"confidence":0.2,"needConfirm":false}"""
        )
        val turn = engine.handle("找一下那个")
        assertEquals(ChatTurnKind.CLARIFY, turn.kind)
        assertTrue(turn.text.isNotBlank())
        assertTrue(turn.cards.isEmpty())
        // 低置信度的明确保险箱意图仍走追问（不转自由对话）
        assertFalse(turn.unknownIntent)
    }

    @Test
    fun unknownIntentProducesClarifyTurn() = runTest {
        val (engine, _, _) = setup(
            """{"intent":"unknown","tool":null,"args":{},"confidence":0.9,"needConfirm":false}"""
        )
        val turn = engine.handle("帮我订机票")
        assertEquals(ChatTurnKind.CLARIFY, turn.kind)
        // 模型判 unknown 时标记给主聊天转为自由对话
        assertTrue(turn.unknownIntent)
    }

    @Test
    fun modelUnavailableProducesFallbackTurn() = runTest {
        val (engine, _, _) = setup()
        val turn = engine.handle("帮我找一下上周的照片")
        assertEquals(ChatTurnKind.FALLBACK, turn.kind)
        assertTrue(turn.text.contains("本地 AI 暂时不可用"))
        assertTrue(turn.cards.isEmpty())
    }

    @Test
    fun lowRiskAutoApproveSkipsConfirmCardAndAuditsAutoApprove() = runTest {
        val (engine, service, audit) = setup(
            """{"intent":"update_tags","tool":"update_tags","args":{"mediaIds":["m-1"],"add":["旅行"]},"confidence":0.9}""",
            autoApproveLowRisk = true
        )
        val turn = engine.handle("给身份证照片加旅行标签")
        assertEquals(ChatTurnKind.EXECUTED, turn.kind)
        assertNull("低风险免确认开启后不再生成确认卡", turn.pending)
        val card = turn.cards.single() as ResultCardData.WriteDone
        assertEquals(1, card.changed)
        assertTrue(turn.text.contains("免确认"))
        assertEquals(listOf("证件", "旅行"), service.media.first().tags)
        val entry = audit.recent(1).first()
        assertEquals("auto_approve", entry.action)
        assertEquals("ok", entry.result)
        assertEquals(AuditActor.AI, entry.actor)
        assertNull(entry.confirmationId)
    }

    @Test
    fun lowRiskAutoApproveStillConfirmsNonLowRiskWrite() = runTest {
        val (engine, service, audit) = setup(
            """{"intent":"create_note","tool":"create_note","args":{"title":"会议记录","content":"下周三复盘"},"confidence":0.9}""",
            autoApproveLowRisk = true
        )
        val turn = engine.handle("帮我记一条笔记：周三复盘，下周三前完成排期")
        assertEquals(ChatTurnKind.CONFIRM, turn.kind)
        assertNotNull(turn.pending)
        assertTrue(service.createNoteCalls.isEmpty())
        assertEquals("prepare", audit.recent(1).first().action)
    }

    @Test
    fun auditEntriesStayFreeOfPasswordsAndMediaSearchNeverExposesSecret() = runTest {
        val (engine, _, audit) = setup(
            """{"intent":"search_media","tool":"search_media","args":{"mediaType":"any"},"confidence":0.9,"needConfirm":false}"""
        )
        engine.handle("找 GitHub 账号")
        engine.handle("找所有照片视频")
        val dump = audit.recent(50).joinToString("\n") { e: AuditEntry ->
            "${e.tool}|${e.action}|${e.argsSummary}|${e.objectIds}|${e.result}"
        }
        assertFalse(dump.contains(password))
    }
}
