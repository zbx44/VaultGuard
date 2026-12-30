package com.vaultguard.app.core.ai.action

import com.vaultguard.app.core.ai.tools.ToolDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DomainRouterTest {

    @Test
    fun routesClearRequestsToExpectedDomain() {
        val cases = mapOf(
            "帮我找一下上周的身份证照片" to ToolDomain.MEDIA,
            "给图片 m-1 加旅行标签" to ToolDomain.MEDIA,
            "把照片 m-1 的标签去掉" to ToolDomain.MEDIA,
            "找一下预算表的文件" to ToolDomain.FILE,
            "把文件 f-1 重命名为年度预算" to ToolDomain.FILE,
            "把文件 f-1 移到工作报告" to ToolDomain.FILE,
            "帮我记一条笔记：周三复盘" to ToolDomain.NOTE,
            "删除笔记 n-1" to ToolDomain.NOTE,
            "找一下关于会议的笔记" to ToolDomain.NOTE,
            "我之前记的报销流程是什么" to ToolDomain.RAG,
            "资料里有没有写路由器的事" to ToolDomain.RAG,
            "我记过的东西里有没有报销流程" to ToolDomain.RAG,
            "修改 GitHub 密码" to ToolDomain.ACCOUNT,
            "删除我的账号" to ToolDomain.ACCOUNT
        )
        for ((text, expected) in cases) {
            assertEquals("「$text」应路由到 $expected", expected, DomainRouter.routeByRules(text))
        }
    }

    @Test
    fun longerPhraseOutweighsShorterOverlap() {
        // “笔记里”3 分压过“笔记”2 分：明确是问资料而非找笔记
        assertEquals(ToolDomain.RAG, DomainRouter.routeByRules("笔记里有没有写路由器密码"))
        // “帮我记”+“记一条”都是记笔记的说法
        assertEquals(ToolDomain.NOTE, DomainRouter.routeByRules("帮我记一条东西"))
        // “资料里”+“资料”压过“密码”
        assertEquals(ToolDomain.RAG, DomainRouter.routeByRules("资料里写的密码在哪"))
    }

    @Test
    fun ambiguousOrUnrelatedTextReturnsNullForSingleStageFallback() {
        // 并列第一（笔记=2 分，记的=2 分）→ 不路由
        assertNull(DomainRouter.routeByRules("我上周记的笔记是什么"))
        // 账号=2 分与文件（文档）=2 分并列
        assertNull(DomainRouter.routeByRules("把文档中台的密码转给同事"))
        // 账号与照片并列
        assertNull(DomainRouter.routeByRules("找一下有账号的照片"))
        // 无任何域信号
        assertNull(DomainRouter.routeByRules("帮我处理一下那个东西"))
        assertNull(DomainRouter.routeByRules("报销流程是什么"))
        assertNull(DomainRouter.routeByRules(""))
        assertNull(DomainRouter.routeByRules("   "))
    }

    @Test
    fun englishKeywordsAreCaseInsensitive() {
        assertEquals(ToolDomain.MEDIA, DomainRouter.routeByRules("find PHOTO from last week"))
        assertEquals(ToolDomain.FILE, DomainRouter.routeByRules("Rename file f-1"))
        assertEquals(ToolDomain.NOTE, DomainRouter.routeByRules("show my last note"))
        assertEquals(ToolDomain.ACCOUNT, DomainRouter.routeByRules("What is my password for GitHub"))
        assertEquals(ToolDomain.RAG, DomainRouter.routeByRules("use rag to answer this"))
    }
}
