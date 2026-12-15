package com.paisa.premium

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator

private val portableMagic = "PAISA-PBKDF2-GCM-1\n".toByteArray(Charsets.US_ASCII)
private val localMagic = "PAISA-DEVICE-GCM-1\n".toByteArray(Charsets.US_ASCII)
private const val saltSize = 16
private const val nonceSize = 12
private const val tagSize = 16
internal const val BACKUP_FILE_MAX = BACKUP_MAX_BYTES + 128

private fun portableKey(password: CharArray, salt: ByteArray): SecretKey {
    require(password.size in 10..1024) { "Use a password with at least 10 characters" }
    val spec = PBEKeySpec(password, salt, 600_000, 256)
    val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    return try { SecretKeySpec(key, "AES") } finally { key.fill(0) }
}

internal fun encryptPortable(plain: ByteArray, password: CharArray): ByteArray {
    require(plain.size in 1..BACKUP_MAX_BYTES)
    val salt = ByteArray(saltSize).also { SecureRandom().nextBytes(it) }
    val nonce = ByteArray(nonceSize).also { SecureRandom().nextBytes(it) }
    val header = portableMagic + salt + nonce
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, portableKey(password, salt), GCMParameterSpec(128, nonce))
    cipher.updateAAD(header)
    return header + cipher.doFinal(plain)
}

internal fun decryptPortable(file: ByteArray, password: CharArray): ByteArray {
    val start = portableMagic.size
    val headerSize = start + saltSize + nonceSize
    require(file.size in (headerSize + tagSize + 1)..BACKUP_FILE_MAX && file.copyOfRange(0, start).contentEquals(portableMagic)) { "Not a supported Paisa encrypted backup" }
    val salt = file.copyOfRange(start, start + saltSize)
    val nonce = file.copyOfRange(start + saltSize, headerSize)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, portableKey(password, salt), GCMParameterSpec(128, nonce))
    cipher.updateAAD(file, 0, headerSize)
    return cipher.doFinal(file, headerSize, file.size - headerSize).also { require(it.size <= BACKUP_MAX_BYTES) }
}

private const val keyAlias = "paisa.local.backup.v1"
private fun deviceKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
    require(create) { "Device backup key unavailable" }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
    }.generateKey()
}

internal fun encryptLocal(plain: ByteArray): ByteArray {
    require(plain.size in 1..BACKUP_MAX_BYTES)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, deviceKey(true))
    val nonce = cipher.iv
    require(nonce.size == nonceSize)
    val header = localMagic + nonce
    cipher.updateAAD(header)
    return header + cipher.doFinal(plain)
}
internal fun decryptLocal(file: ByteArray): ByteArray {
    val start = localMagic.size
    val headerSize = start + nonceSize
    require(file.size in (headerSize + tagSize + 1)..BACKUP_FILE_MAX && file.copyOfRange(0, start).contentEquals(localMagic)) { "Invalid local backup" }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, deviceKey(false), GCMParameterSpec(128, file.copyOfRange(start, headerSize)))
    cipher.updateAAD(file, 0, headerSize)
    return cipher.doFinal(file, headerSize, file.size - headerSize).also { require(it.size <= BACKUP_MAX_BYTES) }
}
