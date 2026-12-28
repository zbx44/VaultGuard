package com.vaultguard.app.core.uc

/**
 * 不支持的输入：非标准加密、私有格式、m3u8 主播放列表 / fMP4 初始化分片 / 网络分片等。
 * message 是给用户看的中文降级引导（例如「请先从 UC 导出为 MP4 再导入」）。
 */
class UcUnsupportedException(message: String) : Exception(message)

/** 导入被用户取消（用于清理半成品后向上抛出） */
class UcImportCancelledException : Exception("已取消导入")
