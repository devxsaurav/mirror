package com.personal.mirror.data.local

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom

/** Argon2id verifiers, stored as `memoryKb:iterations:saltHex:hashHex`. */
internal object PinHasher {
    // OWASP's 12 MiB / 3 iteration Argon2id option, chosen to fit low-memory TV sticks.
    private const val MEMORY_KB = 12 * 1024
    private const val ITERATIONS = 3
    private const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun isValidPin(pin: String): Boolean = pin.length == 4 && pin.all { it in '0'..'9' }

    fun newRecoveryCode(): String = List(4) {
        String(CharArray(4) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] })
    }.joinToString("-")

    fun normalizeRecoveryCode(code: String): String =
        code.uppercase().filter { it.isLetterOrDigit() }

    fun hash(secret: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        return "$MEMORY_KB:$ITERATIONS:${salt.toHex()}:${derive(secret, salt, MEMORY_KB, ITERATIONS).toHex()}"
    }

    fun verify(secret: String, verifier: String): Boolean {
        val parts = verifier.split(':')
        if (parts.size != 4) return false
        val memory = parts[0].toIntOrNull() ?: return false
        val iterations = parts[1].toIntOrNull() ?: return false
        return MessageDigest.isEqual(derive(secret, parts[2].fromHex(), memory, iterations), parts[3].fromHex())
    }

    private fun derive(secret: String, salt: ByteArray, memoryKb: Int, iterations: Int): ByteArray {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(memoryKb)
                .withIterations(iterations)
                .withParallelism(1)
                .build(),
        )
        return ByteArray(32).also { generator.generateBytes(secret.toByteArray(Charsets.UTF_8), it) }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun String.fromHex() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
