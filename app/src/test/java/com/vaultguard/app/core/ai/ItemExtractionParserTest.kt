package com.vaultguard.app.core.ai

import com.vaultguard.app.core.model.ItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemExtractionParserTest {

    @Test
    fun parsesBankCardImage() {
        val raw = """
            类型：银行卡
            标题：招商银行储蓄卡
            银行：招商银行
            开户行：北京分行
            卡号：6225 8800 1234 5678
            持卡人：张三
            备注：无
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.CARD, result.type)
        assertEquals("招商银行储蓄卡", result.title)
        assertEquals("招商银行", result.bankName)
        assertEquals("北京分行", result.branchName)
        assertEquals("6225880012345678", result.cardNumber)
        assertEquals("张三", result.cardHolder)
        assertEquals("", result.note)
        assertTrue(result.hasUsefulInfo)
    }

    @Test
    fun parsesAccountScreenshot() {
        val raw = """
            类型：账号
            标题：GitHub
            账号：octocat
            密码：S3cret!Pass
            网址：https://github.com
            备注：工作账号
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("GitHub", result.title)
        assertEquals("octocat", result.username)
        assertEquals("S3cret!Pass", result.password)
        assertEquals("https://github.com", result.url)
        assertEquals("工作账号", result.note)
    }

    @Test
    fun parsesIdCardAndFillsFallbacks() {
        val raw = """
            类型：证件
            姓名：李四
            证件号：1101 0119 9001 0112 34
            备注：无
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.IDENTITY, result.type)
        assertEquals("李四", result.realName)
        assertEquals("110101199001011234", result.idNumber)
        assertEquals("李四 证件", result.title)
    }

    @Test
    fun toleratesNoiseAndMissingType() {
        val raw = """
            好的，以下是图片中的信息：
            - 账号: wx_abc
            - 密码: p@ssw0rd
            - 网址: weixin.qq.com
            希望能帮到你
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("wx_abc", result.username)
        assertEquals("p@ssw0rd", result.password)
        assertEquals("weixin.qq.com", result.url)
        assertEquals("wx_abc", result.title)
    }

    @Test
    fun unreadableImageHasNoUsefulInfo() {
        val result = ItemExtractionParser.parse("类型：其他\n标题：无\n备注：看不清")
        assertFalse(result.hasUsefulInfo)
        assertEquals("", result.note)
    }

    @Test
    fun ignoresPlaceholderValues() {
        val result = ItemExtractionParser.parse(
            "类型：银行卡\n银行：招商银行\n卡号：无\n持卡人：不确定\n开户行：n/a"
        )
        assertEquals(ItemType.CARD, result.type)
        assertEquals("招商银行", result.bankName)
        assertEquals("", result.cardNumber)
        assertEquals("", result.cardHolder)
        assertEquals("招商银行银行卡", result.title)
    }
}
