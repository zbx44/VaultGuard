package com.vaultguard.app.core.ai

import com.vaultguard.app.core.ai.AiResultParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiResultParserTest {

    @Test
    fun parsesStructuredThreeLineOutput() {
        val raw = "<|im_start|>assistant\n描述：一张蓝色银行卡正面，卡号末四位 1234。\n标签：银行卡，卡片、金融\n类别：银行卡<|im_end|>"
        val parsed = AiResultParser.parse(raw)
        assertEquals("一张蓝色银行卡正面，卡号末四位 1234", parsed.caption)
        assertEquals(listOf("银行卡", "卡片", "金融"), parsed.tags)
        assertEquals("银行卡", parsed.category)
    }

    @Test
    fun toleratesBulletsEnglishColonAndBooleanPrefix() {
        val raw = "1. 描述: 一张餐桌上的火锅和配菜\n2. Tags: 美食, 火锅, 美食\n3. 分类：食物"
        val parsed = AiResultParser.parse(raw)
        assertEquals("一张餐桌上的火锅和配菜", parsed.caption)
        assertEquals(listOf("美食", "火锅"), parsed.tags)
        assertEquals("食物", parsed.category)
    }

    @Test
    fun fallsBackToFirstLineWhenModelIgnoresFormat() {
        val parsed = AiResultParser.parse("画面是一张室内会议照片。\n还有一些人物。")
        assertEquals("画面是一张室内会议照片", parsed.caption)
        assertTrue(parsed.tags.isEmpty())
        assertEquals("", parsed.category)
    }

    @Test
    fun blankOutputYieldsEmptyAnalysis() {
        val parsed = AiResultParser.parse("  <|im_end|> \n")
        assertEquals("", parsed.caption)
        assertTrue(parsed.tags.isEmpty())
        assertEquals("", parsed.category)
    }

    @Test
    fun cleanOutputStripsSpecialTokensAndTail() {
        assertEquals("描述：测试", LocalLlm.cleanOutput("<|im_start|>描述：测试"))
        assertEquals("描述：测试", LocalLlm.cleanOutput("描述：测试<|im_end|>多余内容"))
    }
}
