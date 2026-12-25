package com.dualroute.app.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Version 2 is plaintext. Its checksum detects corruption, not malicious modifications. */
internal object PortableBackup {
    private val plainMagic = "DualRoute/2/plain\n".toByteArray()
    private const val digestSize = 32
    private val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)
    fun filename(version: String, now: LocalDateTime = LocalDateTime.now()) =
        "DualRoute_v" + version + "_" + now.format(timestamp) + ".drbackup"

    fun isEncrypted(file: ByteArray): Boolean {
        require(file.size <= limit)
        if (file.size >= headerSize + 16 && file.copyOf(magic.size).contentEquals(magic)) return true
        require(file.size > plainMagic.size + digestSize && file.copyOf(plainMagic.size).contentEquals(plainMagic)) {
            "文件格式或备份版本不受支持"
        }
        return false
    }

    fun pack(plain: ByteArray): ByteArray {
        val offset = plainMagic.size + digestSize
        require(plain.isNotEmpty() && plain.size <= limit - offset)
        return ByteArray(offset + plain.size).also {
            plainMagic.copyInto(it)
            MessageDigest.getInstance("SHA-256").digest(plain).copyInto(it, plainMagic.size)
            plain.copyInto(it, offset)
        }
    }

    private val magic = "DualRoute/1\n".toByteArray()
    private const val limit = 24 * 1024 * 1024
    private val headerSize = magic.size + 16 + 12
    private val random = SecureRandom()

    fun read(input: InputStream): ByteArray {
        val bytes = object : ByteArrayOutputStream() {
            fun wipe() { buf.fill(0) }
        }
        val buf = ByteArray(32768)
        try {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(bytes.size() + n <= limit) { "备份文件过大" }
                bytes.write(buf, 0, n)
            }
            return bytes.toByteArray()
        } finally {
            buf.fill(0)
            bytes.wipe()
        }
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

    fun open(file: ByteArray, password: CharArray?): ByteArray {
        if (!isEncrypted(file)) {
            val offset = plainMagic.size + digestSize
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(file, offset, file.size - offset)
            require(hash.digest().contentEquals(file.copyOfRange(plainMagic.size, offset))) { "备份已损坏" }
            return file.copyOfRange(offset, file.size)
        }
        requireNotNull(password)
        require(file.size in (headerSize + 16)..limit && file.copyOf(magic.size).contentEquals(magic)) {
            "文件格式或备份版本不受支持"
        }
        return crypt(Cipher.DECRYPT_MODE, file.copyOfRange(headerSize, file.size), file.copyOf(headerSize), password)
    }
}
