package com.vaultguard.app.core.ai

/** 一次图片识别的结果（挂在 UI 上等待用户确认是否写入条目备注） */
data class AiRecognition(
    val imageId: String,
    /** 备注图片所属条目 ID；相册图片为 null */
    val itemId: String?,
    val caption: String,
    val tags: List<String>,
    val category: String
)

/** 发给本地多模态模型的指令模板（带 <__media__> 标记的完整提示词由 LocalLlm 拼接） */
object AiPromptTemplates {
    const val OUTPUT_RULES =
        "严格按以下三行输出，不要输出其他内容：\n" +
            "描述：一句话说明画面内容，不超过60字\n" +
            "标签：用中文逗号分隔，最多5个词\n" +
            "类别：一个词"

    const val NOTE_INSTRUCTION =
        "这是密码保险箱里的一张图片备注。请用中文客观描述图片中可见的信息，方便以后回忆；" +
            "不要猜测看不到的内容。" + OUTPUT_RULES

    const val GALLERY_INSTRUCTION =
        "这是加密相册里的一张照片。请用中文客观描述画面内容。" + OUTPUT_RULES
}
