package com.vaultguard.app.core.ai.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatIntentRouterTest {

    @Test
    fun vaultLookupsAreRoutedToExistingPlanner() {
        assertTrue(ChatIntentRouter.isVaultOperation("找一下上周的身份证照片"))
        assertTrue(ChatIntentRouter.isVaultOperation("文档中台密码"))
        assertTrue(ChatIntentRouter.isVaultOperation("我的 GitHub 账号是什么"))
        assertTrue(ChatIntentRouter.isVaultOperation("查一下我的银行卡"))
        assertTrue(ChatIntentRouter.isVaultOperation("帮我找预算表的文件"))
        assertTrue(ChatIntentRouter.isVaultOperation("我之前记的报销流程是什么"))
    }

    @Test
    fun vaultWritesAndUpdatesAreRoutedToExistingPlanner() {
        assertTrue(ChatIntentRouter.isVaultOperation("帮我记一条笔记：周三复盘，下周三前完成排期调整"))
        assertTrue(ChatIntentRouter.isVaultOperation("记一下明天要交报告"))
        assertTrue(ChatIntentRouter.isVaultOperation("给图片 m-1 加「旅行」标签"))
        assertTrue(ChatIntentRouter.isVaultOperation("把报销文件移到财务文件夹"))
        assertTrue(ChatIntentRouter.isVaultOperation("删除笔记 周三复盘"))
        assertTrue(ChatIntentRouter.isVaultOperation("把这张照片加到旅行相册"))
    }

    @Test
    fun generalChatIsNotTreatedAsVaultOperation() {
        assertFalse(ChatIntentRouter.isVaultOperation("今天天气怎么样"))
        assertFalse(ChatIntentRouter.isVaultOperation("帮我写一首关于春天的诗"))
        assertFalse(ChatIntentRouter.isVaultOperation("讲个笑话"))
        assertFalse(ChatIntentRouter.isVaultOperation("介绍一下唐朝历史"))
        assertFalse(ChatIntentRouter.isVaultOperation("1加1等于几"))
        assertFalse(ChatIntentRouter.isVaultOperation("什么是量子力学"))
        assertFalse(ChatIntentRouter.isVaultOperation("推荐一部好看的电影"))
        assertFalse(ChatIntentRouter.isVaultOperation("我忘记密码了怎么办"))
        assertFalse(ChatIntentRouter.isVaultOperation("你好"))
    }

    @Test
    fun knowledgeQuestionsWithVaultWordsAreNotVaultOperation() {
        // 含「密码」但属于知识问题：不应进入规划器白等一次模型
        assertFalse(ChatIntentRouter.isVaultOperation("密码学是什么"))
        assertFalse(ChatIntentRouter.isVaultOperation("文件加密是什么"))
        assertFalse(ChatIntentRouter.isVaultOperation("文件系统是什么"))
        assertFalse(ChatIntentRouter.isVaultOperation("文件是什么"))
        assertFalse(ChatIntentRouter.isVaultOperation("我记得密码学很有趣"))
        // 收紧过宽的触发短语：「记的 / 之前说」单独出现不再算保险箱操作
        assertFalse(ChatIntentRouter.isVaultOperation("复利是怎么记的"))
        assertFalse(ChatIntentRouter.isVaultOperation("他之前说今天会下雨"))
    }

    @Test
    fun tightenedQuestionFormsStillRouteRealVaultLookups() {
        // 弱疑问词与查询后缀紧邻，或带「我的」时仍是保险箱查询
        assertTrue(ChatIntentRouter.isVaultOperation("我的银行卡是什么"))
        assertTrue(ChatIntentRouter.isVaultOperation("文档中台密码是多少"))
        assertTrue(ChatIntentRouter.isVaultOperation("我的文件有哪些"))
        assertTrue(ChatIntentRouter.isVaultOperation("我记过的东西里有没有报销流程"))
        assertTrue(ChatIntentRouter.isVaultOperation("我之前写过什么"))
        assertTrue(ChatIntentRouter.isVaultOperation("给加密相册里的照片加旅行标签"))
    }

    @Test
    fun blankInputIsNotVaultOperation() {
        assertFalse(ChatIntentRouter.isVaultOperation(""))
        assertFalse(ChatIntentRouter.isVaultOperation("   "))
    }
}
