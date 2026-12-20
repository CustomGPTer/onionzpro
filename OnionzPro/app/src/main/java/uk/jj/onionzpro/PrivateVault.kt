// SPDX-License-Identifier: GPL-3.0-only
// Onionz Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.onionzpro

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PrivateVault(private val context: Context) {
    private val envelope = AtomicFile(File(context.noBackupFilesDir, "vault-envelope.v1"))
    private val random = SecureRandom()
    private var inMemory: ByteArray? = null
    private var keyEpoch = 0L

    internal class PinSetup(internal val epoch: Long, internal val record: JSONObject)

    sealed interface Attempt {
        class Verified internal constructor(internal val key: ByteArray) : Attempt, AutoCloseable {
            override fun close() { key.fill(0) }
        }
        data object Incorrect : Attempt
        data class Delayed(val seconds: Long) : Attempt
    }

    internal fun isOpen(): Boolean = synchronized(this) { inMemory != null }

    internal fun configured(): Boolean = synchronized(this) { record()?.optBoolean("pin") == true }

    @Synchronized
    internal fun usesPassword(): Boolean = record()?.optBoolean("password") == true

    @Synchronized
    internal fun biometricsConfigured(): Boolean = record()?.has("biometric") == true

    @Synchronized
    internal fun prepareBiometrics(enrol: Boolean): Cipher {
        val settings = checkNotNull(record())
        check(settings.getBoolean("pin"))
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (enrol) {
            key()
            // Keep the previous key until authentication and a replacement envelope succeed.
            val alias = BIOMETRIC_ALIAS + java.util.UUID.randomUUID()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true).build())
            cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey())
            pendingBiometric = cipher to alias
        } else {
            val applied = settings.getJSONObject("biometric")
            val key = keys.getKey(applied.getString("alias"), null) as? SecretKey
                ?: throw GeneralSecurityException("Biometric key unavailable")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decode(applied.getString("iv"))))
        }
        return cipher
    }

    @Synchronized
    internal fun completeBiometrics(cipher: Cipher, enrol: Boolean) {
        val settings = checkNotNull(record())
        cipher.updateAAD(BIO_AAD)
        if (enrol) {
            val (expected, alias) = checkNotNull(pendingBiometric)
            check(cipher === expected)
            val raw = key().encoded
            try {
                val former = settings.optJSONObject("biometric")?.optString("alias")
                settings.put("biometric", JSONObject().put("alias", alias)
                    .put("iv", encode(cipher.iv)).put("key", encode(cipher.doFinal(raw))))
                save(settings)
                pendingBiometric = null
                former?.takeIf { it.startsWith(BIOMETRIC_ALIAS) }?.let { removeBiometricKey(it) }
            } finally {
                raw.fill(0)
            }
        } else {
            val applied = settings.getJSONObject("biometric")
            val key = cipher.doFinal(decode(applied.getString("key")))
            try {
                check(key.size == 32)
                settings.put("failures", 0)
                save(settings)
                lock()
                inMemory = key.copyOf()
            } finally {
                key.fill(0)
            }
        }
    }

    @Synchronized
    internal fun abandonBiometrics(expected: Cipher? = null) {
        if (expected != null && pendingBiometric?.first !== expected) return
        pendingBiometric?.second?.let { removeBiometricKey(it) }
        pendingBiometric = null
    }

    @Synchronized
    internal fun disableBiometrics() {
        key()
        val settings = checkNotNull(record())
        val alias = settings.optJSONObject("biometric")?.getString("alias") ?: return
        require(alias.startsWith(BIOMETRIC_ALIAS))
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.deleteEntry(alias)
        check(!store.containsAlias(alias))
        settings.remove("biometric")
        save(settings)
    }

    @Synchronized
    internal fun key(): SecretKey {
        inMemory?.let { return SecretKeySpec(it, "AES") }
        val current = record()
        check(current?.optBoolean("pin") != true && current?.has("auth") != true) { "The private vault is locked" }
        val raw = if (current == null) {
            randomBytes(32).also { save(defaultRecord(it)) }
        } else decode(current.getString("key"))
        check(raw.size == 32)
        inMemory = raw
        return SecretKeySpec(raw, "AES")
    }

    @Synchronized
    internal fun lock() {
        keyEpoch++
        inMemory?.fill(0)
        inMemory = null
    }

    @Synchronized
    internal fun delaySeconds(): Long {
        val current = record() ?: return 0
        if (current.optInt("failures") == 0) return 0
        val originalDelay = current.optLong("delay")
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val sameBoot = current.optInt("boot", -1) == bootCount() && current.optInt("boot", -1) >= 0
        val remaining = if (sameBoot) current.optLong("deadlineElapsed") - nowElapsed
        else (current.optLong("deadlineWall") - nowWall).coerceAtMost(originalDelay)
        return ((remaining.coerceAtLeast(0) + 999) / 1000)
    }

    internal fun preparePin(pin: CharArray, password: Boolean = false): PinSetup {
        require(accepted(pin, password))
        val (epoch, raw) = synchronized(this) {
            check(!configured())
            keyEpoch to key().encoded
        }
        try {
            return PinSetup(epoch, pinRecord(pin, password, raw).put("failures", 0))
        } finally {
            raw.fill(0)
        }
    }

    @Synchronized
    internal fun enablePreparedPin(setup: PinSetup) {
        check(setup.epoch == keyEpoch && inMemory != null && !configured())
        val former = record()?.optJSONObject("auth")?.optString("alias")
        save(setup.record)
        former?.takeIf { it.startsWith(AUTH_ALIAS) }?.let { removeBiometricKey(it) }
    }

    @Synchronized
    internal fun disablePin() {
        val bytes = key().encoded
        try {
            val alias = record()?.optJSONObject("biometric")?.optString("alias")
            save(defaultRecord(bytes))
            alias?.takeIf { it.startsWith(BIOMETRIC_ALIAS) }?.let { removeBiometricKey(it) }
        } finally {
            bytes.fill(0)
        }
    }

    internal fun verifyPin(pin: CharArray): Attempt {
        val current = synchronized(this) {
            val settings = record() ?: return Attempt.Incorrect
            if (!settings.getBoolean("pin") || !accepted(pin, settings.optBoolean("password"))) return Attempt.Incorrect
            val wait = delaySeconds()
            if (wait > 0) return Attempt.Delayed(wait)
            val failures = (settings.optInt("failures") + 1).coerceAtMost(32)
            val delay = (1000L shl failures.coerceAtMost(8)).coerceAtMost(180000)
            settings.put("failures", failures).put("delay", delay).put("boot", bootCount())
                .put("deadlineElapsed", SystemClock.elapsedRealtime() + delay)
                .put("deadlineWall", System.currentTimeMillis() + delay)
            save(settings)
            settings
        }
        val password = current.optBoolean("password")
        val hardwareBound = current.optInt("v", 1) >= 2
        val wrapping = wrappingKey(pin, decode(current.getString("salt")), hardwareBound)
        val result = try {
            decrypt(decode(current.getString("wrapped")), SecretKeySpec(wrapping, "AES"),
                if (password) PASSWORD_AAD else PIN_AAD)
        } catch (_: AEADBadTagException) {
            return Attempt.Incorrect
        } finally {
            wrapping.fill(0)
        }
        try {
            check(result.size == 32)
            // Records from 1.2.0 and earlier are re-sealed with the hardware-bound wrap on the next correct entry.
            val upgraded = if (hardwareBound) null else pinRecord(pin, password, result)
            synchronized(this) {
                if (record()?.toString() != current.toString()) return Attempt.Incorrect
                current.put("failures", 0)
                if (upgraded != null) {
                    current.put("v", upgraded.getInt("v")).put("salt", upgraded.getString("salt"))
                        .put("wrapped", upgraded.getString("wrapped"))
                }
                save(current)
            }
            return Attempt.Verified(result.copyOf())
        } finally {
            result.fill(0)
        }
    }

    @Synchronized
    internal fun applyVerifiedPin(attempt: Attempt.Verified, remove: Boolean, revokeBiometrics: Boolean) {
        lock()
        inMemory = attempt.key.copyOf()
        try {
            if (remove) disablePin()
            if (revokeBiometrics) disableBiometrics()
        } catch (error: Exception) {
            lock()
            throw error
        }
    }

    /** Device lock without a PIN: the data key is sealed by a Keystore key that needs the screen lock or a strong fingerprint. */
    @Synchronized
    internal fun authLockConfigured(): Boolean = record()?.has("auth") == true

    @Synchronized
    internal fun prepareAuthLock(enrol: Boolean): Cipher {
        val settings = record()
        check(settings?.optBoolean("pin") != true)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (enrol) {
            key()
            val alias = AUTH_ALIAS + java.util.UUID.randomUUID()
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .setInvalidatedByBiometricEnrollment(false).build())
            cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey())
            pendingAuth = cipher to alias
        } else {
            val applied = checkNotNull(settings).getJSONObject("auth")
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = keys.getKey(applied.getString("alias"), null) as? SecretKey
                ?: throw GeneralSecurityException("Device lock key unavailable")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decode(applied.getString("iv"))))
        }
        return cipher
    }

    @Synchronized
    internal fun completeAuthLock(cipher: Cipher, enrol: Boolean) {
        val settings = checkNotNull(record())
        check(!settings.optBoolean("pin"))
        cipher.updateAAD(AUTH_AAD)
        if (enrol) {
            val (expected, alias) = checkNotNull(pendingAuth)
            check(cipher === expected)
            val raw = key().encoded
            try {
                val former = settings.optJSONObject("auth")?.optString("alias")
                save(JSONObject().put("pin", false).put("auth", JSONObject().put("alias", alias)
                    .put("iv", encode(cipher.iv)).put("key", encode(cipher.doFinal(raw)))))
                pendingAuth = null
                former?.takeIf { it.startsWith(AUTH_ALIAS) && it != alias }?.let { removeBiometricKey(it) }
            } finally {
                raw.fill(0)
            }
        } else {
            val key = cipher.doFinal(decode(settings.getJSONObject("auth").getString("key")))
            try {
                check(key.size == 32)
                lock()
                inMemory = key.copyOf()
            } finally {
                key.fill(0)
            }
        }
    }

    @Synchronized
    internal fun abandonAuthLock(expected: Cipher? = null) {
        if (expected != null && pendingAuth?.first !== expected) return
        pendingAuth?.second?.let { removeBiometricKey(it) }
        pendingAuth = null
    }

    @Synchronized
    internal fun disableAuthLock() {
        val settings = checkNotNull(record())
        val alias = settings.optJSONObject("auth")?.getString("alias") ?: return
        val raw = key().encoded
        try {
            save(defaultRecord(raw))
        } finally {
            raw.fill(0)
        }
        if (alias.startsWith(AUTH_ALIAS)) removeBiometricKey(alias)
    }

    private fun pinRecord(pin: CharArray, password: Boolean, raw: ByteArray): JSONObject {
        val salt = randomBytes(24)
        val wrapping = wrappingKey(pin, salt, true)
        try {
            val encrypted = encrypt(raw, SecretKeySpec(wrapping, "AES"), if (password) PASSWORD_AAD else PIN_AAD)
            return JSONObject().put("pin", true).put("password", password).put("v", 2)
                .put("salt", encode(salt)).put("wrapped", encode(encrypted))
        } finally {
            wrapping.fill(0)
        }
    }

    /** Version 2 mixes a non-exportable Keystore secret into the Argon2id result, so guesses only work on this phone. */
    private fun wrappingKey(pin: CharArray, salt: ByteArray, hardwareBound: Boolean): ByteArray {
        val derived = derive(pin, salt)
        if (!hardwareBound) return derived
        try {
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(pepperKey())
            val bound = mac.doFinal(PEPPER_LABEL + derived)
            try {
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                digest.update(WRAP_LABEL)
                digest.update(derived)
                digest.update(bound)
                return digest.digest()
            } finally {
                bound.fill(0)
            }
        } finally {
            derived.fill(0)
        }
    }

    private fun pepperKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(PEPPER_ALIAS, null) as? SecretKey)?.let { return it }
        fun generate(strongBox: Boolean): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(PEPPER_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_SHA256).setIsStrongBoxBacked(strongBox).build())
        }.generateKey()
        return try {
            generate(context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE))
        } catch (_: android.security.keystore.StrongBoxUnavailableException) {
            generate(false)
        }
    }

    private fun record(): JSONObject? {
        val raw = try {
            envelope.openRead().use { input ->
                val buffer = ByteArray(4097)
                var size = 0
                while (size < buffer.size) {
                    val read = input.read(buffer, size, buffer.size - size)
                    if (read < 0) break
                    size += read
                }
                check(size < buffer.size) { "Invalid vault envelope size" }
                buffer.copyOf(size)
            }
        } catch (e: FileNotFoundException) {
            if (envelope.baseFile.exists()) throw e
            return null
        }
        val clear = decrypt(raw, deviceKey(false), OUTER_AAD)
        return try {
            JSONObject(clear.toString(Charsets.UTF_8))
        } finally {
            clear.fill(0)
        }
    }

    private fun save(record: JSONObject) {
        val plain = record.toString().toByteArray(Charsets.UTF_8)
        val data = try {
            encrypt(plain, deviceKey(true), OUTER_AAD)
        } finally {
            plain.fill(0)
        }
        writeAtomic(envelope, data)
    }

    private fun deviceKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val active = store.getKey(DEVICE_ALIAS, null)
        if (active is SecretKey) return active
        if (!create || envelope.baseFile.exists()) throw GeneralSecurityException("Vault key unavailable")
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(DEVICE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)
    private var pendingBiometric: Pair<Cipher, String>? = null
    private var pendingAuth: Pair<Cipher, String>? = null

    private fun removeBiometricKey(alias: String) {
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }
    private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private fun defaultRecord(key: ByteArray): JSONObject = JSONObject().put("pin", false).put("key", encode(key))

    internal companion object {
        private const val DEVICE_ALIAS = "uk.jj.onionzpro.vault-envelope.v1"
        private const val BIOMETRIC_ALIAS = "uk.jj.onionzpro.biometric."
        private const val AUTH_ALIAS = "uk.jj.onionzpro.device-lock."
        private const val PEPPER_ALIAS = "uk.jj.onionzpro.pin-pepper.v2"
        private val AUTH_AAD = "Onionz Pro device lock key v1".toByteArray()
        private val PEPPER_LABEL = "Onionz Pro PIN hardware binding v2".toByteArray()
        private val WRAP_LABEL = "Onionz Pro PIN wrap v2".toByteArray()
        private val OUTER_AAD = "Onionz Pro vault envelope v1".toByteArray()
        private val PIN_AAD = "Onionz Pro PIN key v1".toByteArray()
        private val PASSWORD_AAD = "Onionz Pro password key v1".toByteArray()
        private val BIO_AAD = "Onionz Pro biometric key v1".toByteArray()
        const val IV_BYTES = 12

        fun accepted(pin: CharArray, password: Boolean = false): Boolean =
            if (password) pin.size in 10..120 && pin.any { !it.isWhitespace() } && pin.none { it.isISOControl() }
            else pin.size in 6..16 && pin.all { it in '0'..'9' }

        fun derive(pin: CharArray, salt: ByteArray): ByteArray {
            require(salt.size == 24)
            return ByteArray(32).also {
                Argon2BytesGenerator().apply {
                    init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                        .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(65536)
                        .withIterations(3).withParallelism(1).withSalt(salt).build())
                }.generateBytes(pin, it)
            }
        }

        fun encrypt(clear: ByteArray, key: SecretKey, aad: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            check(cipher.iv.size == IV_BYTES)
            return cipher.iv + cipher.doFinal(clear)
        }

        fun decrypt(sealed: ByteArray, key: SecretKey, aad: ByteArray): ByteArray {
            require(sealed.size >= IV_BYTES + 16)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(0, IV_BYTES)))
            cipher.updateAAD(aad)
            return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        }

        fun writeAtomic(file: AtomicFile, bytes: ByteArray) {
            val output = file.startWrite()
            try {
                output.write(bytes)
                output.flush()
                output.fd.sync()
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
        }

        private fun encode(data: ByteArray) = Base64.encodeToString(data, Base64.NO_WRAP)
        private fun decode(data: String) = Base64.decode(data, Base64.NO_WRAP)
    }
}
