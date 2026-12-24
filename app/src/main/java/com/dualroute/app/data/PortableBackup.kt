package com.dualroute.app.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Versioned, authenticated portable format. No device key or password is exported. */
internal object PortableBackup {
    private val magic = "DualRoute/1\n".toByteArray()
    private const val limit = 24 * 1024 * 1024
    private val headerSize = magic.size + 16 + 12
    private val random = SecureRandom()

    fun read(input: InputStream): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buf = ByteArray(32768)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            require(bytes.size() + n <= limit) { "备份文件过大" }
            bytes.write(buf, 0, n)
        }
        return bytes.toByteArray()
    }

    private fun crypt(mode: Int, input: ByteArray, header: ByteArray, password: CharArray): ByteArray {
        val salt = header.copyOfRange(magic.size, magic.size + 16)
        val iv = header.copyOfRange(magic.size + 16, headerSize)
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(header)
            return cipher.doFinal(input)
        } finally { key.fill(0) }
    }

    fun seal(plain: ByteArray, password: CharArray): ByteArray {
        require(password.size >= 8 && plain.size <= limit - headerSize - 16) { "密码过短或配置过大" }
        val header = ByteArray(headerSize).also(random::nextBytes)
        magic.copyInto(header)
        return header + crypt(Cipher.ENCRYPT_MODE, plain, header, password)
    }

    fun open(file: ByteArray, password: CharArray): ByteArray {
        require(file.size in (headerSize + 16)..limit && file.copyOf(magic.size).contentEquals(magic)) {
            "文件格式或备份版本不受支持"
        }
        return crypt(Cipher.DECRYPT_MODE, file.copyOfRange(headerSize, file.size), file.copyOf(headerSize), password)
    }
}
