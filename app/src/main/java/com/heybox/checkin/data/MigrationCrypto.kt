package com.heybox.checkin.data

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 迁移包的外层加密。
 *
 * 和本地存凭据的 Android Keystore 不同：迁移包要离开这台设备，所以用可搬运的密钥——
 * 文件方式由用户口令经 PBKDF2 派生，局域网直传由旧机生成的随机密钥（只放在二维码里，
 * 不走网络）。明文只在内存里，不落临时文件。
 *
 * 容器格式：`HBKM` + 版本 + 模式 + 迭代次数 + 盐 + 随机数 + 密文长度 + AES-GCM 密文，
 * 前面这段头部整体作为 AAD，改一个字节都会解密失败。
 */
internal object MigrationCrypto {

    private val MAGIC = byteArrayOf(0x48, 0x42, 0x4B, 0x4D) // "HBKM"
    private const val FORMAT_VERSION = 1

    const val MODE_PASSPHRASE = 1
    const val MODE_RAW_KEY = 2

    const val MIN_PASSPHRASE = 8
    const val MAX_PASSPHRASE = 128
    const val DEFAULT_ITERATIONS = 210_000
    private const val MIN_ITERATIONS = 10_000
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    const val KEY_BYTES = 32
    private const val TAG_BITS = 128
    const val MAX_CONTAINER_BYTES = 16 * 1024 * 1024

    class MigrationCryptoException(message: String) : Exception(message)

    private fun bad() = MigrationCryptoException("口令不对或文件已损坏")

    fun sealWithPassphrase(
        plain: ByteArray,
        passphrase: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        if (passphrase.size !in MIN_PASSPHRASE..MAX_PASSPHRASE) {
            throw MigrationCryptoException("口令至少 $MIN_PASSPHRASE 位")
        }
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw MigrationCryptoException("加密参数无效")
        }
        checkPlainSize(plain)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val key = deriveKey(passphrase, salt, iterations)
        return try {
            seal(plain, key, MODE_PASSPHRASE, iterations, salt, random)
        } finally {
            key.fill(0)
        }
    }

    fun openWithPassphrase(container: ByteArray, passphrase: CharArray): ByteArray {
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE) throw bad()
        val header = parseHeader(container) ?: throw bad()
        if (header.mode != MODE_PASSPHRASE) throw MigrationCryptoException("这个迁移包不是口令加密的")
        val key = deriveKey(passphrase, header.salt, header.iterations)
        return try {
            open(container, header, key)
        } finally {
            key.fill(0)
        }
    }

    fun sealWithKey(
        plain: ByteArray,
        key: ByteArray,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        if (key.size != KEY_BYTES) throw MigrationCryptoException("密钥长度不对")
        checkPlainSize(plain)
        return seal(plain, key, MODE_RAW_KEY, 0, ByteArray(0), random)
    }

    fun openWithKey(container: ByteArray, key: ByteArray): ByteArray {
        if (key.size != KEY_BYTES) throw bad()
        val header = parseHeader(container) ?: throw bad()
        if (header.mode != MODE_RAW_KEY) throw MigrationCryptoException("这个迁移包需要口令才能打开")
        return open(container, header, key)
    }

    /** 只读容器头，不解密；用于在弹口令框之前判断是不是口令加密的文件。 */
    fun modeOf(container: ByteArray): Int? = parseHeader(container)?.mode

    fun randomKey(random: SecureRandom = SecureRandom()): ByteArray =
        ByteArray(KEY_BYTES).also(random::nextBytes)

    /* ------------------------------------------------------------ 内部 */

    private fun checkPlainSize(plain: ByteArray) {
        if (plain.isEmpty()) throw MigrationCryptoException("内容为空")
        if (plain.size > MAX_CONTAINER_BYTES - 128) throw MigrationCryptoException("内容过大")
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BYTES * 8)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun seal(
        plain: ByteArray,
        key: ByteArray,
        mode: Int,
        iterations: Int,
        salt: ByteArray,
        random: SecureRandom,
    ): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = buildHeader(mode, iterations, salt, nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        val body = cipher.doFinal(plain)
        val out = ByteArrayOutputStream(header.size + 4 + body.size)
        out.write(header)
        writeInt(out, body.size)
        out.write(body)
        return out.toByteArray()
    }

    private fun open(container: ByteArray, header: Header, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        return try {
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, header.nonce),
            )
            cipher.updateAAD(header.bytes)
            cipher.doFinal(container, header.bodyOffset, header.bodyLength)
        } catch (e: Exception) {
            // 口令错、密钥错、密文被改、AAD 被改，都走同一个提示，不给探测空间
            throw bad()
        }
    }

    private fun buildHeader(mode: Int, iterations: Int, salt: ByteArray, nonce: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        out.write(FORMAT_VERSION)
        out.write(mode)
        writeInt(out, iterations)
        out.write(salt.size)
        out.write(salt)
        out.write(nonce.size)
        out.write(nonce)
        return out.toByteArray()
    }

    private data class Header(
        val mode: Int,
        val iterations: Int,
        val salt: ByteArray,
        val nonce: ByteArray,
        /** 从开头到 nonce 末尾，作为 AAD。 */
        val bytes: ByteArray,
        val bodyOffset: Int,
        val bodyLength: Int,
    )

    private fun parseHeader(container: ByteArray): Header? {
        if (container.size < 4 + 1 + 1 + 4 + 1 + 1 + NONCE_BYTES + 4) return null
        if (container.size > MAX_CONTAINER_BYTES) return null
        for (index in MAGIC.indices) {
            if (container[index] != MAGIC[index]) return null
        }
        var offset = MAGIC.size
        if ((container[offset++].toInt() and 0xFF) != FORMAT_VERSION) return null
        val mode = container[offset++].toInt() and 0xFF
        if (mode != MODE_PASSPHRASE && mode != MODE_RAW_KEY) return null
        val iterations = readInt(container, offset) ?: return null
        offset += 4
        val saltLen = container[offset++].toInt() and 0xFF
        // salt 后面至少还要有 nonceLen 这一个字节，offset + saltLen == size 时不能放行
        if (saltLen > 64 || offset + saltLen >= container.size) return null
        val salt = container.copyOfRange(offset, offset + saltLen)
        offset += saltLen
        val nonceLen = container[offset++].toInt() and 0xFF
        if (nonceLen != NONCE_BYTES || offset + nonceLen > container.size) return null
        val nonce = container.copyOfRange(offset, offset + nonceLen)
        offset += nonceLen
        val headerEnd = offset
        val bodyLength = readInt(container, offset) ?: return null
        offset += 4
        if (bodyLength <= 0 || bodyLength != container.size - offset) return null
        when (mode) {
            MODE_PASSPHRASE -> {
                if (saltLen != SALT_BYTES) return null
                if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) return null
            }
            MODE_RAW_KEY -> {
                if (saltLen != 0 || iterations != 0) return null
            }
        }
        return Header(
            mode = mode,
            iterations = iterations,
            salt = salt,
            nonce = nonce,
            bytes = container.copyOfRange(0, headerEnd),
            bodyOffset = offset,
            bodyLength = bodyLength,
        )
    }

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}
