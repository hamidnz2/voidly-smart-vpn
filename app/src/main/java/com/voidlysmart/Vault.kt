package com.voidlysmart

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object Vault {
    private const val ALIAS = "voidly.storage.v1"
    private val deviceKey: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun seal(id: String, text: String) = encrypt(deviceKey, id, text)
    fun open(id: String, bytes: ByteArray) = decrypt(deviceKey, id, bytes)

    internal fun encrypt(key: SecretKey, id: String, text: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toByteArray())
        check(cipher.iv.size == 12)
        val plain = text.toByteArray()
        return try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
    }

    internal fun decrypt(key: SecretKey, id: String, bytes: ByteArray): String {
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try { plain.decodeToString(throwOnInvalidSequence = true) } finally { plain.fill(0) }
    }

    // Only passphrase-encrypted portable exports may reach a document provider.
    private const val MAGIC = "VSM1"
    // Android 7 lacks the SHA-256 SecretKeyFactory on some providers.
    // RFC 8018 section 5.2, exactly one SHA-256 block for AES-256.
    internal fun legacyKdf(pass: CharArray, salt: ByteArray): ByteArray {
        val buf = java.nio.charset.StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(pass))
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)
        if (buf.hasArray()) buf.array().fill(0)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        try { mac.init(SecretKeySpec(bytes, "HmacSHA256")) } finally { bytes.fill(0) }
        val u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val block = u.copyOf()
        try {
            repeat(599_999) {
                mac.update(u)
                mac.doFinal(u, 0)
                for (i in block.indices) block[i] = (block[i].toInt() xor u[i].toInt()).toByte()
            }
            return block
        } finally { u.fill(0) }
    }
    private fun derive(pass: CharArray, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(pass, salt, 600_000, 256)
        return try {
            val raw = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
                catch (_: java.security.NoSuchAlgorithmException) { legacyKdf(pass, salt) }
            try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
        } finally { spec.clearPassword(); pass.fill(' ') }
    }
    fun export(text: String, pass: CharArray): ByteArray = try {
        require(pass.size >= 12)
        val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
        MAGIC.toByteArray() + salt + encrypt(derive(pass, salt), MAGIC, text)
    } finally { pass.fill(' ') }
    fun restore(data: ByteArray, pass: CharArray): String = try {
        require(data.size in 48..MAX_BODY && data.decodeToString(0, 4) == MAGIC)
        decrypt(derive(pass, data.copyOfRange(4, 20)), MAGIC, data.copyOfRange(20, data.size))
    } finally { pass.fill(' ') }
}
