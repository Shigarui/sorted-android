package com.shigarui.sorted.storage

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Review item 06: a copy is only good if it read exactly as many bytes as the source said it had. The stream throws
 * as soon as it runs past [expected] or ends short of it, so the writer fails before the new file takes the real
 * name (and before a move removes its original). The size has to be above zero to be checked: servers report 0 or
 * nothing when they don't know, so a 0 here means "can't tell", not "empty".
 */
class LengthCheckedInputStream(input: InputStream, private val expected: Long, private val name: String) : FilterInputStream(input) {
    var count = 0L
        private set

    private fun grew(): Nothing =
        throw IOException("$name changed while it was being copied (more than the $expected bytes it had), so it wasn't finished")

    private fun short(): Nothing =
        throw IOException("$name ended early ($count of $expected bytes), so the copy wasn't finished")

    override fun read(): Int {
        val b = super.read()
        if (b < 0) { if (count != expected) short() } else if (++count > expected) grew()
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n < 0) { if (count != expected) short() } else { count += n; if (count > expected) grew() }
        return n
    }

    override fun skip(n: Long): Long = super.skip(n).also { count += it }
    override fun markSupported() = false
}

object StreamCheck {
    /** [input] wrapped in a length check when [expected] is a known size (above zero). */
    fun checked(input: InputStream, expected: Long, name: String): InputStream =
        if (expected > 0) LengthCheckedInputStream(input, expected, name) else input

    /**
     * After a write to a server: the size it reports for the new file must match. A server that reports no size
     * (0) or no file (some clouds list new files late) can't be checked and passes; the stream check covered it.
     */
    fun confirmSize(name: String, expected: Long, reported: FileEntry?) {
        if (expected <= 0 || reported == null || reported.isDir || reported.size <= 0) return
        if (reported.size != expected) {
            throw IOException("The copy of $name is ${reported.size} bytes instead of $expected, so the original was kept")
        }
    }
}

/**
 * Review item 07: temporary files used while a file is written are owned by one operation. Each name carries a random
 * code, and writes to the same target are taken one at a time in this app (manual transfers, rules and sync alike),
 * so a second job or a late clean-up never touches another job's file.
 */
object TargetLocks {
    fun newOpId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(8)

    private fun key(path: String) = path.replace('\\', '/').trimEnd('/').lowercase()

    private val mutexes = HashMap<String, Pair<kotlinx.coroutines.sync.Mutex, Int>>()
    private val locks = HashMap<String, Pair<java.util.concurrent.locks.ReentrantLock, Int>>()

    suspend fun <T> withTarget(path: String, block: suspend () -> T): T {
        val k = key(path)
        val m = synchronized(mutexes) {
            val (mx, n) = mutexes[k] ?: (kotlinx.coroutines.sync.Mutex() to 0)
            mutexes[k] = mx to n + 1
            mx
        }
        try {
            m.lock()
            try { return block() } finally { m.unlock() }
        } finally {
            synchronized(mutexes) {
                val (mx, n) = mutexes[k] ?: return@synchronized
                if (n <= 1) mutexes.remove(k) else mutexes[k] = mx to n - 1
            }
        }
    }

    fun <T> withTargetBlocking(path: String, block: () -> T): T {
        val k = key(path)
        val l = synchronized(locks) {
            val (lk, n) = locks[k] ?: (java.util.concurrent.locks.ReentrantLock() to 0)
            locks[k] = lk to n + 1
            lk
        }
        try {
            l.lock()
            try { return block() } finally { l.unlock() }
        } finally {
            synchronized(locks) {
                val (lk, n) = locks[k] ?: return@synchronized
                if (n <= 1) locks.remove(k) else locks[k] = lk to n - 1
            }
        }
    }
}
