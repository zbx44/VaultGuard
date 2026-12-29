package com.vaultguard.app.core.ai

import com.vaultguard.app.core.model.ItemType
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemExtractorTest {

    private class RecordingAnalyze(
        private val handler: suspend (Int, String, Int) -> String
    ) {
        val instructions = mutableListOf<String>()
        val maxTokens = mutableListOf<Int>()
        var calls = 0

        suspend fun analyze(bytes: ByteArray, instruction: String, maxTokens: Int): String {
            calls++
            instructions.add(instruction)
            this.maxTokens.add(maxTokens)
            return handler(calls, instruction, maxTokens)
        }
    }

    @Test
    fun githubCardIsClassifiedThenRepairedWhenAccountLooksWrong() = runTest {
        val recorder = RecordingAnalyze { index, instruction, _ ->
            when (index) {
                1 -> {
                    assertTrue(instruction.contains("判断它主要是什么类型"))
                    "账号密码"
                }
                2 -> {
                    // 按类型使用“账号密码”专用提示词（含帐户名称/站点说明与示例）
                    assertTrue(instruction.contains("帐户名称"))
                    assertTrue(instruction.contains("不要把密码填到账号里"))
                    """
                        类型：账号
                        标题：密码
                        账号：demo_user
                        密码：demo_user
                        网址：https://github.com/login
                        备注：未添加任何备注
                    """.trimIndent()
                }
                else -> {
                    assertTrue(instruction.contains("只读取“标题”和“账号”"))
                    "标题：GitHub\n账号：demo@example.com"
                }
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1, 2, 3))

        assertEquals(3, recorder.calls)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("GitHub", result.title)
        assertEquals("demo@example.com", result.username)
        assertEquals("demo_user", result.password)
        assertEquals("https://github.com/login", result.url)
        assertEquals("", result.note)
        assertFalse(result.accountLooksUncertain)
    }

    @Test
    fun cardImageUsesCardPromptAndNeedsNoRepair() = runTest {
        val recorder = RecordingAnalyze { index, _, _ ->
            when (index) {
                1 -> "银行卡"
                2 -> """
                    类型：银行卡
                    银行：招商银行
                    开户行：北京分行
                    卡号：6225 8800 1234 5678
                    持卡人：张三
                """.trimIndent()
                else -> error("银行卡不应触发账号补读")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(2, recorder.calls)
        assertTrue(recorder.instructions[1].contains("这是密码保险箱里的一张“银行卡”图片"))
        assertEquals(ItemType.CARD, result.type)
        assertEquals("招商银行银行卡", result.title)
        assertEquals("招商银行", result.bankName)
        assertEquals("北京分行", result.branchName)
        assertEquals("6225880012345678", result.cardNumber)
        assertEquals("张三", result.cardHolder)
        assertEquals("", result.username)
    }

    @Test
    fun noteImageUsesNotePromptAndKeepsOtherNote() = runTest {
        val recorder = RecordingAnalyze { index, instruction, _ ->
            when (index) {
                1 -> "其他备注"
                2 -> {
                    assertTrue(instruction.contains("其他备注"))
                    "类型：其他\n标题：门禁密码\n备注：小区门禁：#1234；物业电话：010-12345678"
                }
                else -> error("其他备注不应触发账号补读")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(2, recorder.calls)
        assertEquals(ItemType.CUSTOM, result.type)
        assertEquals("门禁密码", result.title)
        assertEquals("小区门禁：#1234；物业电话：010-12345678", result.note)
        assertEquals("", result.username)
        assertTrue(result.hasUsefulInfo)
    }

    @Test
    fun noRepairWhenAccountLooksNormal() = runTest {
        val recorder = RecordingAnalyze { index, _, _ ->
            when (index) {
                1 -> "账号密码"
                else -> "类型：账号\n标题：GitHub\n账号：octocat@example.com\n密码：S3cret!Pass\n网址：https://github.com/login"
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(2, recorder.calls)
        assertEquals("GitHub", result.title)
        assertEquals("octocat@example.com", result.username)
        assertEquals("S3cret!Pass", result.password)
        assertFalse(result.accountLooksUncertain)
    }

    @Test
    fun repairFailureClearsSuspiciousAccountInsteadOfKeepingPasswordAsAccount() = runTest {
        val recorder = RecordingAnalyze { index, _, _ ->
            when (index) {
                1 -> "账号密码"
                2 -> "类型：账号\n标题：密码\n账号：demo_user\n密码：demo_user\n网址：https://github.com/login"
                else -> error("补读调用失败")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(3, recorder.calls)
        assertEquals("GitHub", result.title)
        assertEquals("", result.username)
        assertEquals("demo_user", result.password)
    }

    @Test
    fun classificationFailureFallsBackToGenericPrompt() = runTest {
        val recorder = RecordingAnalyze { index, instruction, _ ->
            when (index) {
                1 -> error("分类调用失败")
                2 -> {
                    assertTrue(instruction == ItemExtractionPrompts.GENERIC_INSTRUCTION)
                    "类型：证件\n姓名：李四\n证件号：110101199001011234"
                }
                else -> error("证件不应补读")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(2, recorder.calls)
        assertEquals(ItemType.IDENTITY, result.type)
        assertEquals("李四", result.realName)
        assertEquals("110101199001011234", result.idNumber)
        assertEquals("李四 证件", result.title)
    }

    @Test
    fun accountScreenshotMisclassifiedAsNoteIsRecoveredByPasswordRead() = runTest {
        // 复现：聊天里拍照新增，分类误判成“其他备注”，只读出 标题=DemoPass123、备注=DemoPass123
        val recorder = RecordingAnalyze { index, instruction, _ ->
            when (index) {
                1 -> "其他备注"
                2 -> {
                    assertTrue(instruction.contains("其他备注"))
                    "类型：其他\n标题：DemoPass123\n备注：DemoPass123"
                }
                3 -> {
                    // 备注结果太短 → 再用账号提示词识别一次，结果完整就改判为账号
                    assertTrue(instruction.contains("这是密码保险箱里的一张“账号密码”图片"))
                    """
                        类型：账号
                        标题：密码保险箱界面
                        账号：13800138000
                        密码：DemoPass123
                        网址：www.example.net
                        备注：未添加任何备注
                    """.trimIndent()
                }
                else -> error("账号信息已完整，不应再补读")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(3, recorder.calls)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("Example", result.title)
        assertEquals("13800138000", result.username)
        assertEquals("DemoPass123", result.password)
        assertEquals("www.example.net", result.url)
        assertEquals("", result.note)
        assertTrue(result.looksLikeAccount())
    }

    @Test
    fun noteStaysCustomWhenPasswordRereadIsNotAnAccount() = runTest {
        val recorder = RecordingAnalyze { index, instruction, _ ->
            when (index) {
                1 -> "其他备注"
                2 -> "类型：其他\n标题：WiFi 密码\n备注：家里 WiFi：Home-5G；密码：abc12345；管理地址：192.168.1.1"
                3 -> {
                    // 备注里带“密码”线索 → 会尝试按账号再读一次，但没有网站/邮箱/手机号，结果不能被当成账号
                    assertTrue(instruction.contains("账号密码"))
                    "类型：账号\n账号：Home-5G\n密码：abc12345\n网址：192.168.1.1"
                }
                else -> error("普通备注不应触发补读")
            }
        }
        val extractor = ItemExtractor(analyze = recorder::analyze)
        val result = extractor.extract(byteArrayOf(1))

        assertEquals(3, recorder.calls)
        assertEquals(ItemType.CUSTOM, result.type)
        assertEquals("WiFi 密码", result.title)
        assertEquals("家里 WiFi：Home-5G；密码：abc12345；管理地址：192.168.1.1", result.note)
        assertEquals("", result.username)
    }

    @Test
    fun extractionTimeoutGivesReadableError() = runTest {
        val recorder = RecordingAnalyze { index, _, _ ->
            when (index) {
                1 -> "账号密码"
                else -> {
                    delay(5_000)
                    "类型：账号"
                }
            }
        }
        val budget = AiBudget.DEFAULT.copy(timeoutMs = 200L)
        val extractor = ItemExtractor(analyze = recorder::analyze, budget = { budget })
        val error = runCatching { extractor.extract(byteArrayOf(1)) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertTrue(error?.message.orEmpty().contains("超时"))
    }
}
