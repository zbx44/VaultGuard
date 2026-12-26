package com.vaultguard.app.core.crypto

import com.vaultguard.app.core.model.VaultItem

/**
 * 仅存在于内存的解锁会话。锁定时立刻把 VMK 清零并释放明文条目引用，
 * 避免明文长时间驻留内存或出现在堆转储中。
 */
class VaultSession internal constructor(
    val masterKey: ByteArray,
    val items: MutableList<VaultItem>
) {
    @Volatile
    var isLocked: Boolean = false
        private set

    fun lock() {
        if (isLocked) return
        isLocked = true
        masterKey.wipe()
        items.clear()
    }

    fun find(id: String): VaultItem? = items.firstOrNull { it.id == id }

    fun upsert(item: VaultItem) {
        val index = items.indexOfFirst { it.id == item.id }
        if (index >= 0) items[index] = item else items.add(item)
    }

    fun remove(id: String): Boolean = items.removeAll { it.id == id }
}
