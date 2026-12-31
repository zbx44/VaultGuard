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
    fun blankInputIsNotVaultOperation() {
        assertFalse(ChatIntentRouter.isVaultOperation(""))
        assertFalse(ChatIntentRouter.isVaultOperation("   "))
    }
}
