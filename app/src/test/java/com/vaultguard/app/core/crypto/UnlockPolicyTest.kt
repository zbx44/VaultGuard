package com.vaultguard.app.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockPolicyTest {

    @Test
    fun firstWrongPasswordDoesNotLockOut() {
        assertEquals(0L, UnlockPolicy.lockoutMillisAfter(1))
        assertFalse(UnlockPolicy.shouldWipe(1))
        assertEquals(4, UnlockPolicy.remainingAttempts(1))
    }

    @Test
    fun secondWrongPasswordLocksThirtySeconds() {
        assertEquals(30_000L, UnlockPolicy.lockoutMillisAfter(2))
        assertFalse(UnlockPolicy.shouldWipe(2))
        assertEquals(3, UnlockPolicy.remainingAttempts(2))
    }

    @Test
    fun thirdWrongPasswordLocksOneMinute() {
        assertEquals(60_000L, UnlockPolicy.lockoutMillisAfter(3))
        assertFalse(UnlockPolicy.shouldWipe(3))
        assertEquals(2, UnlockPolicy.remainingAttempts(3))
    }

    @Test
    fun fourthWrongPasswordLocksTwoMinutes() {
        assertEquals(120_000L, UnlockPolicy.lockoutMillisAfter(4))
        assertFalse(UnlockPolicy.shouldWipe(4))
        assertEquals(1, UnlockPolicy.remainingAttempts(4))
    }

    @Test
    fun fifthWrongPasswordWipesDataAndResetsApp() {
        assertTrue(UnlockPolicy.shouldWipe(5))
        assertEquals(0L, UnlockPolicy.lockoutMillisAfter(5))
        assertEquals(0, UnlockPolicy.remainingAttempts(5))
        // 超过上限（异常旧数据）同样立即清空
        assertTrue(UnlockPolicy.shouldWipe(6))
        assertEquals(0L, UnlockPolicy.lockoutMillisAfter(6))
    }

    @Test
    fun constantsExposePolicyThroughCryptoConstants() {
        assertEquals(5, CryptoConstants.MAX_FAILED_ATTEMPTS)
        assertArrayEqualsLongs(
            longArrayOf(0L, 0L, 30_000L, 60_000L, 120_000L),
            CryptoConstants.LOCKOUT_STEPS_MS
        )
        assertEquals(0L, UnlockPolicy.lockoutMillisAfter(0))
    }

    private fun assertArrayEqualsLongs(expected: LongArray, actual: LongArray) {
        assertEquals(expected.toList(), actual.toList())
    }
}
