package com.sdprojectgh.distbuilder

import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

enum class Phase { IDLE, RUNNING, SUCCESS, FAILED }

/** State shared between the build service and the screen (both live in the same process). */
object BuildState {
    @Volatile var phase: Phase = Phase.IDLE
    @Volatile var result: String = ""
    @Volatile var process: Process? = null
    @Volatile var cancelled: Boolean = false
    @Volatile var listener: (() -> Unit)? = null

    private val log = StringBuilder()
    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicBoolean(false)

    @Synchronized
    fun reset() {
        log.setLength(0)
        phase = Phase.RUNNING
        result = ""
        cancelled = false
        changed()
    }

    @Synchronized
    fun append(line: String) {
        log.append(line).append('\n')
        if (log.length > 200_000) log.delete(0, log.length - 150_000)
        changed()
    }

    @Synchronized
    fun logText(): String = log.toString()

    fun finish(p: Phase, message: String) {
        phase = p
        result = message
        changed()
    }

    fun cancel() {
        cancelled = true
        process?.destroyForcibly()
    }

    private fun changed() {
        if (pending.compareAndSet(false, true)) {
            main.postDelayed({
                pending.set(false)
                listener?.invoke()
            }, 200)
        }
    }
}
