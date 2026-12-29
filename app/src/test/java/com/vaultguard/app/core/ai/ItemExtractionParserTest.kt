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
        // 标题缺失时按网址域名补出网站名，不再用账号兜底
        assertEquals("微信", result.title)
    }

    @Test
    fun accountCardWithPasswordLabelAsTitleGetsSiteName() {
        // 复现：模型把“密码”当标题、把密码抄成账号
        val raw = """
            类型：账号
            标题：密码
            账号：zhouboxin44
            密码：zhouboxin44
            网址：https://github.com/login
            备注：未添加任何备注
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("GitHub", result.title)
        assertEquals("zhouboxin44", result.username)
        assertEquals("zhouboxin44", result.password)
        assertEquals("https://github.com/login", result.url)
        assertEquals("", result.note)
        assertTrue(result.accountLooksUncertain)
    }

    @Test
    fun acceptsLocalizedFieldAliases() {
        val raw = """
            类型：账号
            标题：密码
            帐户名称：864533127@qq.com
            站点：https://github.com/login
            密码：zhouboxin44
            备注：未添加任何备注
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals("GitHub", result.title)
        assertEquals("864533127@qq.com", result.username)
        assertEquals("zhouboxin44", result.password)
        assertEquals("https://github.com/login", result.url)
        assertEquals("", result.note)
        assertFalse(result.accountLooksUncertain)
    }

    @Test
    fun genericTitleNeverFallsBackToPassword() {
        // 没有网址且账号等于密码时，标题不能取密码当兜底
        val raw = """
            类型：账号
            标题：密码
            账号：zhouboxin44
            密码：zhouboxin44
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals("账号信息", result.title)
        assertTrue(result.accountLooksUncertain)
    }

    @Test
    fun repairFillsAccountAndRejectsPasswordDuplicate() {
        val base = ItemExtractionParser.parse(
            "类型：账号\n标题：密码\n账号：zhouboxin44\n密码：zhouboxin44\n网址：https://github.com/login"
        )
        val repaired = ItemExtractionParser.applyRepair(
            base,
            "标题：GitHub\n账号：864533127@qq.com"
        )
        assertEquals("GitHub", repaired.title)
        assertEquals("864533127@qq.com", repaired.username)
        assertEquals("zhouboxin44", repaired.password)
        assertEquals("https://github.com/login", repaired.url)

        // 补读仍返回密码本身：不接受，清空账号，避免把密码保存成账号
        val bad = ItemExtractionParser.applyRepair(base, "标题：GitHub\n账号：zhouboxin44")
        assertEquals("", bad.username)
        assertEquals("GitHub", bad.title)
    }

    @Test
    fun parsesOtherNoteImage() {
        val raw = """
            类型：其他
            标题：WiFi 密码
            备注：家里 WiFi：Home-5G；密码：abc12345；管理地址：192.168.1.1
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw, forcedType = ItemType.CUSTOM)
        assertEquals(ItemType.CUSTOM, result.type)
        assertEquals("WiFi 密码", result.title)
        assertEquals("家里 WiFi：Home-5G；密码：abc12345；管理地址：192.168.1.1", result.note)
        assertEquals("", result.username)
        assertTrue(result.hasUsefulInfo)
    }

    @Test
    fun parseTypeReadsClassificationOutput() {
        assertEquals(ItemType.PASSWORD, ItemExtractionParser.parseType("账号密码"))
        assertEquals(ItemType.CARD, ItemExtractionParser.parseType("银行卡"))
        assertEquals(ItemType.IDENTITY, ItemExtractionParser.parseType("证件"))
        assertEquals(ItemType.CUSTOM, ItemExtractionParser.parseType("其他备注"))
        assertEquals(null, ItemExtractionParser.parseType("看不出来"))
    }

    @Test
    fun uiDescriptionTitleIsReplacedByDomainName() {
        // 复现：模型把标题写成“密码保险箱界面”，应改用网址域名主体
        val raw = """
            类型：账号
            标题：密码保险箱界面
            账号：13568950367
            密码：wenz1260
            网址：www.3chuang.net
            备注：未添加任何备注
        """.trimIndent()
        val result = ItemExtractionParser.parse(raw)
        assertEquals(ItemType.PASSWORD, result.type)
        assertEquals("3chuang", result.title)
        assertEquals("13568950367", result.username)
        assertEquals("wenz1260", result.password)
        assertEquals("www.3chuang.net", result.url)
        assertEquals("", result.note)
        assertTrue(result.looksLikeAccount())
    }

    @Test
    fun looksLikeAccountNeedsRealSiteOrAccountSignal() {
        fun parsed(raw: String) = ItemExtractionParser.parse(raw, forcedType = ItemType.PASSWORD)

        assertTrue(
            parsed("标题：GitHub\n账号：octocat@example.com\n密码：S3cret!Pass\n网址：github.com").looksLikeAccount()
        )
        assertTrue(parsed("标题：某App\n账号：13800138000\n密码：abc12345").looksLikeAccount())
        // 路由器管理地址（纯 IP）+ 一个 WiFi 密码 不算账号
        assertFalse(parsed("标题：WiFi\n密码：abc12345\n网址：192.168.1.1").looksLikeAccount())
        assertFalse(parsed("标题：门禁\n密码：1234").looksLikeAccount())
        assertTrue(ItemExtractionParser.looksLikeSite("https://github.com/login"))
        assertFalse(ItemExtractionParser.looksLikeSite("192.168.1.1"))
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
