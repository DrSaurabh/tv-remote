package app.tvremote.tv

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The engine's thread. A task that fails is logged, and the thread goes on. */
class RealLoop(private val journal: Journal, private val clock: () -> Long) : Loop {
    private val thread = ScheduledThreadPoolExecutor(1) { Thread(it, "engine").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }

    override fun now(): Long = clock()

    override fun post(task: () -> Unit) { thread.execute { run(task) } }

    override fun after(ms: Long, task: () -> Unit): Cancel {
        val future = thread.schedule({ run(task) }, maxOf(ms, 0), TimeUnit.MILLISECONDS)
        return Cancel { future.cancel(false) }
    }

    private fun run(task: () -> Unit) = try { task() } catch (error: Exception) { journal.trouble("engine task failed", error) }
}
