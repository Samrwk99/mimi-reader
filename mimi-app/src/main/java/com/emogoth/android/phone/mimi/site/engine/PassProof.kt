package com.emogoth.android.phone.mimi.site.engine

import java.lang.Long.rotateRight
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The last step of a LynxChan posting pass. Once the user has solved the captcha, the site hands out
 * a pass with a scrambled number on it, and the visitor's device has to work out which number that
 * is before the pass counts. The site's own page does the same with a script.
 */
internal object PassProof {
    private const val ROUNDS = 16384
    private const val LONGS = 8

    /**
     * The number that turns [session] into [hash], or null when none was found within [limitMillis].
     * Uses every core, and takes from a second to a minute. Only the start of the result is worked
     * out, because it already can't match by chance.
     */
    fun find(session: String, hash: ByteArray, limitMillis: Long = 4 * 60 * 1000L): Int? {
        if (hash.size < LONGS * 8) return null
        val target = LongArray(LONGS) { readLong(hash, it * 8) }
        val key = Key(session.toByteArray(Charsets.UTF_8))
        val next = AtomicInteger(0)
        val found = AtomicInteger(-1)
        val end = System.nanoTime() + limitMillis * 1_000_000
        val workers = List(Runtime.getRuntime().availableProcessors().coerceIn(1, 8)) {
            thread(name = "PassProof-$it", priority = Thread.NORM_PRIORITY - 1) {
                val sha = Sha512()
                while (found.get() < 0 && System.nanoTime() < end && !Thread.currentThread().isInterrupted) {
                    val code = next.getAndIncrement()
                    if (key.derive(sha, code.toString()).contentEquals(target)) found.set(code)
                }
            }
        }
        try {
            workers.forEach { it.join() }
        } catch (e: InterruptedException) {
            workers.forEach { it.interrupt() }
            throw java.io.InterruptedIOException("Stopped")
        }
        return found.get().takeIf { it >= 0 }
    }

    private fun readLong(bytes: ByteArray, start: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = value shl 8 or (bytes[start + i].toLong() and 0xff)
        return value
    }

    /** The session, prepared once so every try starts halfway. */
    private class Key(session: ByteArray) {
        private val inner: LongArray
        private val outer: LongArray

        init {
            val sha = Sha512()
            val key = if (session.size > Sha512.BLOCK) sha.hash(session) else LongArray(16).also {
                val padded = session.copyOf(Sha512.BLOCK)
                for (i in 0 until 16) it[i] = readLong(padded, i * 8)
            }
            val padded = key.copyOf(16)
            inner = Sha512.start().also { sha.add(it, LongArray(16) { i -> padded[i] xor 0x3636363636363636L }) }
            outer = Sha512.start().also { sha.add(it, LongArray(16) { i -> padded[i] xor 0x5c5c5c5c5c5c5c5cL }) }
        }

        /** The first 64 bytes of PBKDF2 with HMAC-SHA512, with [code] as the salt. */
        fun derive(sha: Sha512, code: String): LongArray {
            // Everything hashed below is one block long: the data, an end mark, and the length in bits.
            val block = LongArray(16)
            val first = code.toByteArray(Charsets.UTF_8) + byteArrayOf(0, 0, 0, 1, 0x80.toByte())
            val bytes = first.copyOf(Sha512.BLOCK)
            for (i in 0 until 16) block[i] = readLong(bytes, i * 8)
            block[15] = (Sha512.BLOCK + first.size - 1) * 8L

            val state = LongArray(LONGS)
            val result = LongArray(LONGS)
            for (round in 0 until ROUNDS) {
                inner.copyInto(state)
                sha.add(state, block)
                state.copyInto(block)
                block[8] = Long.MIN_VALUE
                if (round == 0) for (i in 9 until 15) block[i] = 0
                block[15] = (Sha512.BLOCK + LONGS * 8) * 8L
                outer.copyInto(state)
                sha.add(state, block)
                state.copyInto(block)
                for (i in 0 until LONGS) result[i] = result[i] xor state[i]
            }
            return result
        }
    }

    /** Android's own version sets itself up again for each of the millions of steps, which is far slower. */
    private class Sha512 {
        private val words = LongArray(80)

        fun hash(data: ByteArray): LongArray {
            val padded = data.copyOf((data.size + 17 + BLOCK - 1) / BLOCK * BLOCK)
            padded[data.size] = 0x80.toByte()
            val state = start()
            val block = LongArray(16)
            for (offset in padded.indices step BLOCK) {
                for (i in 0 until 16) block[i] = readLong(padded, offset + i * 8)
                if (offset + BLOCK == padded.size) block[15] = data.size * 8L
                add(state, block)
            }
            return state
        }

        fun add(state: LongArray, block: LongArray) {
            val w = words
            val k = K
            block.copyInto(w)
            for (i in 16 until 80) {
                val x = w[i - 15]
                val y = w[i - 2]
                w[i] = w[i - 16] + w[i - 7] + (rotateRight(x, 1) xor rotateRight(x, 8) xor (x ushr 7)) +
                        (rotateRight(y, 19) xor rotateRight(y, 61) xor (y ushr 6))
            }
            var a = state[0]
            var b = state[1]
            var c = state[2]
            var d = state[3]
            var e = state[4]
            var f = state[5]
            var g = state[6]
            var h = state[7]
            for (i in 0 until 80) {
                val one = h + (rotateRight(e, 14) xor rotateRight(e, 18) xor rotateRight(e, 41)) +
                        ((e and f) xor (e.inv() and g)) + k[i] + w[i]
                val two = (rotateRight(a, 28) xor rotateRight(a, 34) xor rotateRight(a, 39)) +
                        ((a and b) xor (a and c) xor (b and c))
                h = g
                g = f
                f = e
                e = d + one
                d = c
                c = b
                b = a
                a = one + two
            }
            state[0] += a
            state[1] += b
            state[2] += c
            state[3] += d
            state[4] += e
            state[5] += f
            state[6] += g
            state[7] += h
        }

        companion object {
            const val BLOCK = 128
            private val PRIMES = generateSequence(2) { it + 1 }.filter { n -> (2 until n).none { n % it == 0 } }.take(80).toList()
            private val K = LongArray(80) { root(PRIMES[it], 3) }

            fun start() = START.copyOf()

            private val START = LongArray(8) { root(PRIMES[it], 2) }

            /** The first 64 bits after the point of a square or cube root, which is how the standard picks its constants. */
            private fun root(prime: Int, power: Int): Long {
                val scaled = java.math.BigInteger.valueOf(prime.toLong()).shiftLeft(64 * power)
                var low = java.math.BigInteger.ZERO
                var high = java.math.BigInteger.ONE.shiftLeft(70)
                while (high - low > java.math.BigInteger.ONE) {
                    val middle = (low + high).shiftRight(1)
                    if (middle.pow(power) <= scaled) low = middle else high = middle
                }
                return low.toLong()
            }
        }
    }
}
