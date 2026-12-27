package com.personal.mirror.data.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class AesSegmentDecryptionTest {
    private val key = ByteArray(16) { (it * 7 + 3).toByte() }
    private val iv = ByteArray(16) { (255 - it).toByte() }

    /** Serves at most [maxChunk] bytes per read so block boundaries fall between reads. */
    private class TrickleInputStream(private val data: ByteArray, private val maxChunk: Int) : InputStream() {
        private var pos = 0

        override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            val n = minOf(len, maxChunk, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    private class StopNow : RuntimeException()

    private fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(plain)
    }

    private class Run(val plain: ByteArray, val returned: Long, val ciphertextSeen: Long, val reads: Int)

    private fun decrypt(
        cipherText: ByteArray,
        maxChunk: Int = Int.MAX_VALUE,
        cancel: () -> Unit = {},
    ): Run {
        val out = ByteArrayOutputStream()
        var seen = 0L
        var reads = 0
        val returned = ParallelSegmentDownloader.decryptAes128CbcStreaming(
            input = TrickleInputStream(cipherText, maxChunk),
            output = out,
            key = key,
            iv = iv,
            onCiphertext = { seen += it; reads++ },
            checkCancelled = cancel,
        )
        return Run(out.toByteArray(), returned, seen, reads)
    }

    @Test
    fun streamedDecryptionMatchesOneShotCipherAcrossChunkBoundaries() {
        // Sizes straddle the 16-byte block and the 64 KiB IO buffer.
        for (size in listOf(0, 1, 15, 16, 17, 64 * 1024, 2 * 64 * 1024 + 5)) {
            val plain = ByteArray(size) { (it * 31 % 251).toByte() }
            val enc = encrypt(plain)

            val tiny = decrypt(enc, maxChunk = 7)
            assertArrayEquals("tiny reads, size=$size", plain, tiny.plain)
            assertEquals("returned count, size=$size", size.toLong(), tiny.returned)

            val big = decrypt(enc)
            assertArrayEquals("full reads, size=$size", plain, big.plain)
            assertEquals(size.toLong(), big.returned)
        }
    }

    @Test
    fun reportsEveryCiphertextByteExactlyOnce() {
        val enc = encrypt(ByteArray(150_000) { it.toByte() })
        val run = decrypt(enc, maxChunk = 1000)
        assertEquals(enc.size.toLong(), run.ciphertextSeen)
        assertTrue("streamed in several reads", run.reads > 1)
    }

    @Test
    fun invalidPaddingFailsWithBadPaddingException() {
        // Encrypting a zero block with NoPadding yields a final plaintext byte of 0,
        // which PKCS#5 never allows, so the final doFinal must reject it.
        val c = Cipher.getInstance("AES/CBC/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val badPadding = c.doFinal(ByteArray(32))

        val result = runCatching { decrypt(badPadding, maxChunk = 5) }
        assertTrue(result.exceptionOrNull() is BadPaddingException)
    }

    @Test
    fun nonBlockAlignedCiphertextFailsWithIllegalBlockSize() {
        val truncated = encrypt(ByteArray(100)).copyOf(40)

        val result = runCatching { decrypt(truncated) }
        assertTrue(result.exceptionOrNull() is IllegalBlockSizeException)
    }

    @Test
    fun cancellationStopsBetweenChunksWithoutReadingTheRest() {
        val enc = encrypt(ByteArray(200_000))
        var checks = 0

        val result = runCatching {
            decrypt(enc, maxChunk = 1024, cancel = { if (++checks > 3) throw StopNow() })
        }

        assertTrue(result.exceptionOrNull() is StopNow)
        // Checks run twice per loop iteration, so the 4th check stops it in iteration 2.
        assertEquals(4, checks)
    }
}
