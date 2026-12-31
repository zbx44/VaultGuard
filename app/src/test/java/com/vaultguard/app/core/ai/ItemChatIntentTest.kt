package com.vaultguard.app.core.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemChatIntentTest {

    @Test
    fun recognizesAddToPersonalInfoRequests() {
        assertTrue(ItemChatIntent.isAddToPersonalInfo(""))
        assertTrue(ItemChatIntent.isAddToPersonalInfo("把这个加到个人信息"))
        assertTrue(ItemChatIntent.isAddToPersonalInfo("帮我保存到个人信息"))
        assertTrue(ItemChatIntent.isAddToPersonalInfo("新增一个账号"))
        assertTrue(ItemChatIntent.isAddToPersonalInfo("录入这张银行卡"))
    }

    @Test
    fun doesNotTreatMediaActionsAsAddToPersonalInfo() {
        assertFalse(ItemChatIntent.isAddToPersonalInfo("给这张图加标签"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("把这张照片加到相册"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("移到回收站"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("删除这张照片"))
    }

    @Test
    fun questionsAboutImageAreNotTreatedAsAddToPersonalInfo() {
        assertFalse(ItemChatIntent.isAddToPersonalInfo("这张图片里有什么"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("帮我识别这张图里的文字"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("这张图里加了几个人"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("图片中保存的是什么"))
        assertFalse(ItemChatIntent.isAddToPersonalInfo("总结一下这张图片的内容"))
    }
}
