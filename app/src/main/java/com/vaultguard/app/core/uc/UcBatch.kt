package com.vaultguard.app.core.uc

/** 批量导入中单个请求的失败信息（index 为请求在待导入清单中的顺序，从 0 开始） */
data class UcImportFailure(
    val index: Int,
    val name: String,
    val message: String
)

/**
 * 批量导入结果：
 * - successIds：本次已加密入库的视频条目 ID（按导入顺序）；
 * - succeededIndexes：已成功的请求下标，导入页据此从待导入清单移除成功项，失败项保留可重试；
 * - cancelled：用户取消（当前视频已回滚，之前已完成的保留）；
 * - failures：逐个捕获的失败原因，不中断后续视频。
 */
data class UcImportBatchResult(
    val total: Int,
    val successIds: List<String>,
    val succeededIndexes: Set<Int>,
    val failures: List<UcImportFailure>,
    val cancelled: Boolean
) {
    val allSucceeded: Boolean
        get() = !cancelled && failures.isEmpty() && total > 0 && successIds.size == total
}

/** 批量导入文案（纯 Kotlin，可单测） */
object UcBatchText {

    fun progress(index: Int, total: Int, name: String, detail: String? = null): String {
        val head = if (total > 1) "正在导入 ${index + 1}/$total：$name" else "正在导入：$name"
        return if (detail.isNullOrBlank()) head else "$head · $detail"
    }

    fun errorSummary(result: UcImportBatchResult): String? {
        if (result.failures.isEmpty()) return null
        val prefix = if (result.successIds.isNotEmpty()) {
            "已成功导入 ${result.successIds.size} 个，${result.failures.size} 个失败（失败项已保留在待导入清单，可处理后重试）："
        } else {
            "以下 ${result.failures.size} 个视频未能导入："
        }
        return prefix + "\n" + result.failures.joinToString("\n") { "· ${it.name}：${it.message}" }
    }

    fun completeToast(count: Int, firstName: String): String = when {
        count <= 0 -> ""
        count == 1 -> "已导入 UC 视频：$firstName（已加密存储）"
        else -> "已导入 $count 个 UC 视频（已加密存储）"
    }

    fun cancelToast(completed: Int): String = if (completed <= 0) {
        "已取消导入，未留下任何文件"
    } else {
        "已取消导入：已完成 $completed 个，当前视频未保留"
    }
}
