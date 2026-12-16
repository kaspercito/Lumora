package com.lagradost.cloudstream3.ui.account

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal object ProfilePin {
    private const val prefix = "pin1:"
    private val failures = mutableMapOf<String, Pair<Int, Long>>()
    fun valid(value: String) = value.length in 4..8 && value.all { it in '0'..'9' }
    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    private fun derive(pin: String, salt: ByteArray): String {
        // PBKDF2WithHmacSHA1 is available on API 23 and above.
        val spec = PBEKeySpec(pin.toCharArray(), salt, 210_000, 160)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded.hex()
        } finally { spec.clearPassword() }
    }
    fun encode(pin: String): String {
        require(valid(pin))
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return prefix + salt.hex() + ":" + derive(pin, salt)
    }
    fun encoded(value: String) = value.matches(Regex("pin1:[a-f0-9]{32}:[a-f0-9]{40}"))
    fun remaining(value: String): Long = synchronized(failures) {
        ((failures[value]?.second ?: 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
    }
    fun verify(value: String, input: String): Boolean {
        if (remaining(value) > 0) return false
        val ok = if (encoded(value)) {
            val salt = value.split(':')[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            MessageDigest.isEqual(derive(input, salt).toByteArray(), value.substringAfterLast(':').toByteArray())
        } else value.length == 4 && value == input
        synchronized(failures) {
            if (ok) failures.remove(value) else {
                val count = (failures[value]?.first ?: 0) + 1
                failures[value] = if (count >= 5) 0 to (System.currentTimeMillis() + 30_000) else count to 0L
            }
        }
        return ok
    }
}
