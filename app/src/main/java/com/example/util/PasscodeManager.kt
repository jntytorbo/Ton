package com.example.util

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Result of an unlock verification attempt.
 */
sealed class PasscodeUnlockResult {
    data object Success : PasscodeUnlockResult()
    data class Invalid(val remainingAttemptsBeforeLockout: Int) : PasscodeUnlockResult()
    data class LockedOut(val remainingSeconds: Int) : PasscodeUnlockResult()
    data object Unavailable : PasscodeUnlockResult()
}

/**
 * Auto-lock delay options after the app moves to the background.
 */
enum class PasscodeAutoLockTimeout(
    val id: String,
    val delayMs: Long
) {
    IMMEDIATE("immediate", 0L),
    SECONDS_30("30s", 30_000L),
    MINUTE_1("1m", 60_000L),
    MINUTES_5("5m", 300_000L);

    companion object {
        fun fromId(raw: String?): PasscodeAutoLockTimeout {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.id == normalized } ?: IMMEDIATE
        }
    }
}

/**
 * Secure hashing, verification, format validation, and lockout protection for app passcodes.
 *
 * - New passcodes use PBKDF2WithHmacSHA256 with a random 16-byte per-device salt and 60,000 iterations.
 * - Legacy unsalted/static-salt SHA-256 hashes remain verifiable so existing users are never locked out,
 *   and can be transparently upgraded to PBKDF2 on the next successful unlock via [isLegacyHash].
 * - Comparisons use constant-time [MessageDigest.isEqual].
 */
object PasscodeManager {
    private const val LEGACY_SALT = "GOONY_VAULT_PASSCODE_SALT_v1"
    private const val PBKDF2_PREFIX = "pbkdf2"
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 60_000
    private const val PBKDF2_KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    const val PIN_LENGTH = 4

    private const val PREFS_NAME = "passcode_security_prefs"
    private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
    private const val KEY_LOCKOUT_UNTIL_WALL_MS = "lockout_until_wall_ms"
    private const val KEY_LOCKOUT_UNTIL_ELAPSED_MS = "lockout_until_elapsed_ms"
    private const val KEY_AUTO_LOCK_TIMEOUT = "auto_lock_timeout"

    private const val FIRST_LOCKOUT_THRESHOLD = 5
    private const val SECOND_LOCKOUT_THRESHOLD = 8
    private const val THIRD_LOCKOUT_THRESHOLD = 10

    private val secureRandom = SecureRandom()

    fun isValidPinFormat(code: String): Boolean =
        code.length == PIN_LENGTH && code.all { it in '0'..'9' }

    fun isLegacyHash(storedHash: String): Boolean {
        val trimmed = storedHash.trim()
        return trimmed.isNotEmpty() && !trimmed.startsWith("$PBKDF2_PREFIX$")
    }

    fun hashPasscode(code: String): String {
        require(isValidPinFormat(code)) { "Passcode must be exactly $PIN_LENGTH digits" }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val derived = derivePbkdf2(code.toCharArray(), salt, PBKDF2_ITERATIONS, PBKDF2_KEY_LENGTH_BITS)
        val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
        val hashB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        return "$PBKDF2_PREFIX$$PBKDF2_ITERATIONS$$saltB64$$hashB64"
    }

    fun verifyPasscode(enteredCode: String, storedHash: String): Boolean {
        val trimmedStored = storedHash.trim()
        if (!isValidPinFormat(enteredCode) || trimmedStored.isEmpty()) return false

        return if (trimmedStored.startsWith("$PBKDF2_PREFIX$")) {
            val parts = trimmedStored.split('$')
            if (parts.size != 4) return false
            val iterations = parts[1].toIntOrNull()?.takeIf { it in 10_000..500_000 } ?: return false
            val salt = runCatching { Base64.decode(parts[2], Base64.NO_WRAP) }.getOrNull() ?: return false
            val expectedHash = runCatching { Base64.decode(parts[3], Base64.NO_WRAP) }.getOrNull() ?: return false
            if (salt.isEmpty() || expectedHash.isEmpty()) return false
            val actualHash = derivePbkdf2(
                enteredCode.toCharArray(),
                salt,
                iterations,
                expectedHash.size * 8
            )
            MessageDigest.isEqual(actualHash, expectedHash)
        } else {
            // Backwards-compatible legacy SHA-256 verification with constant-time comparison
            val expectedBytes = hexToBytes(trimmedStored) ?: return false
            val actualBytes = MessageDigest.getInstance("SHA-256")
                .digest("$LEGACY_SALT:$enteredCode".toByteArray(Charsets.UTF_8))
            MessageDigest.isEqual(actualBytes, expectedBytes)
        }
    }

    private fun derivePbkdf2(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBits: Int
    ): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, keyLengthBits)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            password.fill('\u0000')
        }
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0 || hex.isEmpty()) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hex[i * 2].digitToIntOrNull(16) ?: return null
            val lo = hex[i * 2 + 1].digitToIntOrNull(16) ?: return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Device-local lockout & auto-lock timeout persistence
    // -------------------------------------------------------------------------

    private fun securityPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getAutoLockTimeout(context: Context): PasscodeAutoLockTimeout {
        val raw = runCatching { securityPrefs(context).getString(KEY_AUTO_LOCK_TIMEOUT, null) }.getOrNull()
        return PasscodeAutoLockTimeout.fromId(raw)
    }

    fun setAutoLockTimeout(context: Context, timeout: PasscodeAutoLockTimeout) {
        runCatching {
            securityPrefs(context).edit()
                .putString(KEY_AUTO_LOCK_TIMEOUT, timeout.id)
                .apply()
        }
    }

    fun getRemainingLockoutSeconds(context: Context): Int {
        val prefs = securityPrefs(context)
        val wallUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_WALL_MS, 0L)
        val elapsedUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, 0L)
        if (wallUntil <= 0L && elapsedUntil <= 0L) return 0

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val remainingElapsed = if (elapsedUntil > nowElapsed) elapsedUntil - nowElapsed else 0L
        val remainingWall = if (wallUntil > nowWall) wallUntil - nowWall else 0L
        val remainingMs = maxOf(remainingElapsed, remainingWall).coerceAtMost(5 * 60 * 1000L)
        return if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()
    }

    fun recordFailedAttempt(context: Context): Int {
        val prefs = securityPrefs(context)
        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        val lockoutMs = when {
            attempts >= THIRD_LOCKOUT_THRESHOLD -> 5 * 60 * 1000L
            attempts >= SECOND_LOCKOUT_THRESHOLD -> 60 * 1000L
            attempts >= FIRST_LOCKOUT_THRESHOLD -> 30 * 1000L
            else -> 0L
        }
        val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts)
        if (lockoutMs > 0L) {
            editor
                .putLong(KEY_LOCKOUT_UNTIL_WALL_MS, System.currentTimeMillis() + lockoutMs)
                .putLong(KEY_LOCKOUT_UNTIL_ELAPSED_MS, SystemClock.elapsedRealtime() + lockoutMs)
        }
        editor.apply()
        return if (lockoutMs > 0L) ((lockoutMs + 999L) / 1000L).toInt() else 0
    }

    fun getRemainingAttemptsBeforeLockout(context: Context): Int {
        val attempts = securityPrefs(context).getInt(KEY_FAILED_ATTEMPTS, 0)
        return when {
            attempts < FIRST_LOCKOUT_THRESHOLD -> FIRST_LOCKOUT_THRESHOLD - attempts
            attempts < SECOND_LOCKOUT_THRESHOLD -> SECOND_LOCKOUT_THRESHOLD - attempts
            attempts < THIRD_LOCKOUT_THRESHOLD -> THIRD_LOCKOUT_THRESHOLD - attempts
            else -> 0
        }
    }

    fun resetFailedAttempts(context: Context) {
        runCatching {
            securityPrefs(context).edit()
                .remove(KEY_FAILED_ATTEMPTS)
                .remove(KEY_LOCKOUT_UNTIL_WALL_MS)
                .remove(KEY_LOCKOUT_UNTIL_ELAPSED_MS)
                .apply()
        }
    }
}
