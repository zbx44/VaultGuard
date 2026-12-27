package com.vaultguard.app.core.crypto

import com.vaultguard.app.core.model.VaultItem
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * 信封加密（Envelope Encryption）核心：
 *
 *  主密码 --PBKDF2-HMAC-SHA256(600k, salt)--> KEK --AES-256-GCM--> wrappedVMK
 *  随机 VMK(32B) --AES-256-GCM(每条独立 IV + AAD)--> 条目密文
 *
 * 主密码是唯一解锁凭据且不落盘；换主密码只需重新封装 VMK，无需重加密所有条目；
 * 换机导入只需同一个主密码即可解开 VMK。
 */
class VaultCryptoService {
    private val masterKeyAad = CryptoConstants.AAD_MASTER_KEY.toByteArray(Charsets.UTF_8)

    fun createVault(password: CharArray): VaultFile {
        val salt = AesGcmCipher.randomBytes(CryptoConstants.SALT_BYTES)
        val vmk = AesGcmCipher.randomBytes(CryptoConstants.MASTER_KEY_BYTES)
        val kek = KeyDerivation.derive(password, salt)
        return try {
            val wrapped = AesGcmCipher.encrypt(kek, vmk, masterKeyAad)
            VaultFile(
                kdf = KdfParams(salt = salt.toBase64()),
                wrappedMasterKey = wrapped,
                items = emptyList()
            )
        } finally {
            kek.wipe()
            vmk.wipe()
        }
    }

    /** 用主密码解封 VMK 并解密全部条目；GCM 认证失败即视为密码错误或文件被篡改 */
    fun unlockWithPassword(password: CharArray, file: VaultFile): Result<VaultSession> {
        if (file.lockedUntil > System.currentTimeMillis()) {
            return Result.failure(SecurityException("Temporary lockout"))
        }
        val salt = file.kdf.salt.fromBase64()
        val kek = KeyDerivation.derive(password, salt, file.kdf.iterations)
        return try {
            val vmk = AesGcmCipher.decrypt(kek, file.wrappedMasterKey, masterKeyAad)
            val session = try {
                VaultSession(vmk, openItems(file.items, vmk).toMutableList())
            } catch (t: Throwable) {
                vmk.wipe()
                throw t
            }
            Result.success(session)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            kek.wipe()
        }
    }

    /** 修改主密码：VMK 不变，只换 salt/KEK 并重封装 */
    fun changeMasterPassword(
        oldPassword: CharArray,
        newPassword: CharArray,
        file: VaultFile
    ): Result<VaultFile> {
        val oldKek = KeyDerivation.derive(oldPassword, file.kdf.salt.fromBase64(), file.kdf.iterations)
        val newSalt = AesGcmCipher.randomBytes(CryptoConstants.SALT_BYTES)
        val newKek = KeyDerivation.derive(newPassword, newSalt)
        return try {
            val vmk = AesGcmCipher.decrypt(oldKek, file.wrappedMasterKey, masterKeyAad)
            val newWrapped = try {
                AesGcmCipher.encrypt(newKek, vmk, masterKeyAad)
            } finally {
                vmk.wipe()
            }
            Result.success(
                file.copy(
                    kdf = KdfParams(salt = newSalt.toBase64()),
                    wrappedMasterKey = newWrapped,
                    failedAttempts = 0,
                    lockedUntil = 0L,
                    updatedAt = System.currentTimeMillis()
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            oldKek.wipe()
            newKek.wipe()
        }
    }

    fun sealItem(item: VaultItem, masterKey: ByteArray): SealedItem {
        val plaintext = VaultFile.JsonCodec.encodeToString(item).toByteArray(Charsets.UTF_8)
        val blob = AesGcmCipher.encrypt(masterKey, plaintext, CryptoConstants.itemAad(item.id))
        plaintext.wipe()
        return SealedItem(item.id, blob)
    }

    fun openItem(sealed: SealedItem, masterKey: ByteArray): VaultItem {
        val plaintext = AesGcmCipher.decrypt(masterKey, sealed.blob, CryptoConstants.itemAad(sealed.id))
        return try {
            VaultFile.JsonCodec.decodeFromString<VaultItem>(plaintext.decodeToString())
        } finally {
            plaintext.wipe()
        }
    }

    fun openItems(items: List<SealedItem>, masterKey: ByteArray): List<VaultItem> =
        items.map { openItem(it, masterKey) }

    fun sealAll(items: List<VaultItem>, masterKey: ByteArray): List<SealedItem> =
        items.map { sealItem(it, masterKey) }

    /** 校验导入文件是否具备完整的密文封装结构（不泄露任何明文） */
    fun validateImport(file: VaultFile): Boolean =
        file.kdf.iterations >= 100_000 &&
            file.kdf.salt.fromBase64().size == CryptoConstants.SALT_BYTES &&
            runCatching { file.wrappedMasterKey.iv.fromBase64().size == CryptoConstants.IV_BYTES }.getOrDefault(false)
}
