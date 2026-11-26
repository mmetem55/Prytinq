package com.mmetem55.prytinq.print.queue

import com.mmetem55.prytinq.print.JobStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

enum class QueueStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

/** One entry of the print queue. [S] is whatever the task reports as its stage (the UI passes `JobStage`). */
data class QueuedJob<S>(
    val id: Long,
    val label: String,
    val status: QueueStatus = QueueStatus.QUEUED,
    val stage: S? = null,
    val fraction: Float = 0f,
    val error: Throwable? = null,
) {
    val finished: Boolean get() = status == QueueStatus.DONE || status == QueueStatus.FAILED || status == QueueStatus.CANCELLED
    val retryable: Boolean get() = status == QueueStatus.FAILED || status == QueueStatus.CANCELLED
}

/** What a running task sees: a cancel flag to poll, and a way to report progress. */
class JobControl<S> internal constructor(private val flag: AtomicBoolean, private val progress: (S, Float) -> Unit) {
    fun isCancelled(): Boolean = flag.get()
    fun report(stage: S, fraction: Float) = progress(stage, fraction)
}

/**
 * A serial print queue: jobs run one at a time in the order they were added, so native drivers that allow only one job (the HP filter, a USB pipe) never
 * see two at once. Nothing is persisted: if the process dies the queue is gone.
 */
class JobQueue<S>(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val maxFinished: Int = 20,
    private val onFinished: (QueuedJob<S>, Throwable?) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private val tasks = HashMap<Long, (JobControl<S>) -> Unit>()
    private val flags = HashMap<Long, AtomicBoolean>()
    private val _jobs = MutableStateFlow<List<QueuedJob<S>>>(emptyList())
    private var workerRunning = false
    private var lastId = 0L

    val jobs: StateFlow<List<QueuedJob<S>>> = _jobs.asStateFlow()

    /** True while any job is queued or running. */
    fun hasUnfinished(): Boolean = _jobs.value.any { !it.finished }

    /** The job that is running now, if any. */
    fun running(): QueuedJob<S>? = _jobs.value.firstOrNull { it.status == QueueStatus.RUNNING }

    fun enqueue(label: String, task: (JobControl<S>) -> Unit): Long {
        val id: Long
        synchronized(lock) {
            id = nextId()
            tasks[id] = task
            flags[id] = AtomicBoolean(false)
            _jobs.update { it + QueuedJob(id, label) }
            startWorkerLocked()
        }
        return id
    }

    /** Queued jobs are dropped at once; the running job gets its cancel flag set and ends when the task notices. */
    fun cancel(id: Long) {
        var finishedNow: QueuedJob<S>? = null
        synchronized(lock) {
            val job = _jobs.value.firstOrNull { it.id == id } ?: return
            when (job.status) {
                QueueStatus.QUEUED -> {
                    flags[id]?.set(true)
                    finishedNow = job.copy(status = QueueStatus.CANCELLED)
                    replaceLocked(finishedNow!!)
                    trimLocked()
                }
                QueueStatus.RUNNING -> flags[id]?.set(true)
                else -> {}
            }
        }
        finishedNow?.let { onFinished(it, null) }
    }

    /** Cancels the running job and every queued one. */
    fun cancelAll() {
        _jobs.value.filter { !it.finished }.forEach { cancel(it.id) }
    }

    /** Re-queues a FAILED or CANCELLED job as a new entry (new id) at the end of the queue; the old entry goes away. */
    fun retry(id: Long): Long? {
        synchronized(lock) {
            val job = _jobs.value.firstOrNull { it.id == id } ?: return null
            val task = tasks[id]
            if (!job.retryable || task == null) return null
            _jobs.update { list -> list.filterNot { it.id == id } }
            tasks.remove(id); flags.remove(id)
            val newId = nextId()
            tasks[newId] = task
            flags[newId] = AtomicBoolean(false)
            _jobs.update { it + QueuedJob(newId, job.label) }
            startWorkerLocked()
            return newId
        }
    }

    /** Removes a finished entry from the list. */
    fun dismiss(id: Long) {
        synchronized(lock) {
            if (_jobs.value.firstOrNull { it.id == id }?.finished != true) return
            _jobs.update { list -> list.filterNot { it.id == id } }
            tasks.remove(id); flags.remove(id)
        }
    }

    fun clearFinished() {
        synchronized(lock) {
            val done = _jobs.value.filter { it.finished }.map { it.id }
            _jobs.update { list -> list.filterNot { it.finished } }
            done.forEach { tasks.remove(it); flags.remove(it) }
        }
    }

    private fun nextId(): Long {
        lastId = maxOf(System.currentTimeMillis(), lastId + 1)
        return lastId
    }

    private fun replaceLocked(job: QueuedJob<S>) {
        _jobs.update { list -> list.map { if (it.id == job.id) job else it } }
    }

    /** Keeps at most [maxFinished] finished entries (the oldest go first) and frees their tasks. */
    private fun trimLocked() {
        val finished = _jobs.value.filter { it.finished }
        val drop = finished.take((finished.size - maxFinished).coerceAtLeast(0)).map { it.id }.toSet()
        if (drop.isEmpty()) return
        _jobs.update { list -> list.filterNot { it.id in drop } }
        drop.forEach { tasks.remove(it); flags.remove(it) }
    }

    private fun startWorkerLocked() {
        if (workerRunning) return
        workerRunning = true
        scope.launch(dispatcher) { runWorker() }
    }

    private suspend fun runWorker() {
        try {
            while (true) {
                val next: QueuedJob<S>
                val task: (JobControl<S>) -> Unit
                val flag: AtomicBoolean
                synchronized(lock) {
                    val job = _jobs.value.firstOrNull { it.status == QueueStatus.QUEUED }
                    if (job == null) { workerRunning = false; return }
                    next = job.copy(status = QueueStatus.RUNNING)
                    replaceLocked(next)
                    task = tasks[job.id]!!
                    flag = flags[job.id]!!
                }
                var error: Throwable? = null
                try {
                    withContext(dispatcher) {
                        task(JobControl(flag) { stage, f ->
                            _jobs.update { list -> list.map { if (it.id == next.id) it.copy(stage = stage, fraction = f) else it } }
                        })
                    }
                } catch (t: Throwable) {
                    error = t
                }
                val last: QueuedJob<S>
                synchronized(lock) {
                    val cur = _jobs.value.firstOrNull { it.id == next.id } ?: next
                    val status = when {
                        error == null -> QueueStatus.DONE
                        flag.get() || error is CancellationException -> QueueStatus.CANCELLED
                        else -> QueueStatus.FAILED
                    }
                    last = cur.copy(status = status, error = if (status == QueueStatus.FAILED) error else null)
                    replaceLocked(last)
                    if (status == QueueStatus.DONE) { tasks.remove(last.id); flags.remove(last.id) }
                    trimLocked()
                }
                runCatching { onFinished(last, error) }
                if (error is CancellationException && !scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive) {
                    synchronized(lock) { workerRunning = false }
                    return
                }
            }
        } finally {
            // Scope cancelled mid-loop: let a later enqueue start a new worker.
            synchronized(lock) { workerRunning = false }
        }
    }
}
