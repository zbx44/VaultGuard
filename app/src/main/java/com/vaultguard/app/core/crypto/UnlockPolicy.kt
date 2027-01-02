package com.vaultguard.app.core.crypto

/**
 * 主密码连续输错策略（v1.18.0）：
 * 第 1 次输错不锁定；第 2 次锁定 30 秒；第 3 次锁定 1 分钟；第 4 次锁定 2 分钟；
 * 第 5 次清空全部数据并初始化应用。成功解锁后计数归零。
 * 纯 Kotlin、无 Android 依赖，便于 JVM 单元测试。
 */
object UnlockPolicy {
    /** 连续输错达到该次数即清空数据并重置应用 */
    const val MAX_FAILED_ATTEMPTS = 5

    /** 下标为「连续输错次数」，值为本次错误后的锁定时长（毫秒）：1→0，2→30s，3→60s，4→120s，5→清空 */
    val LOCKOUT_STEPS_MS = longArrayOf(0L, 0L, 30_000L, 60_000L, 120_000L)

    /** 第 [failedAttempts] 次输错后的锁定时长；达到上限返回 0（由 [shouldWipe] 接管） */
    fun lockoutMillisAfter(failedAttempts: Int): Long {
        if (failedAttempts <= 0 || shouldWipe(failedAttempts)) return 0L
        return LOCKOUT_STEPS_MS[failedAttempts.coerceAtMost(LOCKOUT_STEPS_MS.lastIndex)]
    }

    /** 连续输错达到上限：清空数据、初始化应用 */
    fun shouldWipe(failedAttempts: Int): Boolean = failedAttempts >= MAX_FAILED_ATTEMPTS

    /** 清空之前还可再尝试的次数 */
    fun remainingAttempts(failedAttempts: Int): Int =
        (MAX_FAILED_ATTEMPTS - failedAttempts).coerceAtLeast(0)
}
