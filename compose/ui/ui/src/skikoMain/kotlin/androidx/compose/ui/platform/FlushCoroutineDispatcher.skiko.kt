/*
 * Copyright 2021 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package androidx.compose.ui.platform

import androidx.compose.ui.internal.getCurrentThreadId
import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.handleCoroutineException
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Dispatcher with the ability to immediately perform (flush) all pending tasks.
 * Without a flush all tasks are dispatched in the dispatcher provided by [scope].
 *
 * Multiple [dispatch] calls before a host turn are coalesced into a bounded number of host
 * drains (at most two, so a nested host event loop such as Swing's `SecondaryLoop` can still
 * pump remaining queued tasks), draining each batch in FIFO order.
 */
@OptIn(InternalCoroutinesApi::class)
internal class FlushCoroutineDispatcher(
    scope: CoroutineScope
) : CoroutineDispatcher(), Delay {
    // Dispatcher should always be alive, even if the outer Job is cancelled; SupervisorJob keeps
    // uncaught exceptions from fallback delayed-task coroutines from cancelling this scope.
    // TODO replace it by scope.coroutineContext[CoroutineDispatcher] when it will be no longer experimental
    private val scope = CoroutineScope(scope.coroutineContext.minusKey(Job) + SupervisorJob())
    private val immediateTasks = ImmediateTaskQueue()
    private val delayedTasks = ArrayDeque<Runnable>()
    private val immediateTasksLock = makeSynchronizedObject()
    private val delayedTasksLock = makeSynchronizedObject()
    private var scheduledDrains = 0
    // A task without its own host post still needs a retry if all pending drains fail.
    private var piggybacked = false
    private var isLaunchingNestedBackup = false
    @Volatile
    private var performingRunThreadId = NO_THREAD_ID
    private val runLock = makeSynchronizedObject()

    override fun isDispatchNeeded(context: CoroutineContext): Boolean {
        val dispatcher = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
        return dispatcher?.isDispatchNeeded(context) ?: true
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        var shouldSchedule = false
        var taskSeq = 0L
        synchronized(immediateTasksLock) {
            taskSeq = immediateTasks.enqueue(block)
            // Keep up to 2 host drains pending for multi-task queues so a nested host event loop
            // (e.g. Swing SecondaryLoop) entered by the first task can still pump remaining tasks.
            if (scheduledDrains < 2 && immediateTasks.size > scheduledDrains) {
                scheduledDrains++
                shouldSchedule = true
            } else {
                piggybacked = true
            }
        }
        if (shouldSchedule) {
            launchDrain(hasRollback = true, rollbackSeq = taskSeq)
        }
    }

    private fun shouldForceDispatchOnCurrentThread(): Boolean {
        val runThreadId = performingRunThreadId
        if (runThreadId == NO_THREAD_ID || runThreadId != getCurrentThreadId()) return false
        val hostDispatcher =
            scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
        return hostDispatcher != null && !hostDispatcher.isDispatchNeeded(scope.coroutineContext)
    }

    // Tracks one scheduled host drain so its slot is released at most once (on drain start,
    // sync cancellation, async completion with cause, or a throw from launch).
    private inner class DrainSlot {
        private var released = false

        fun releaseLocked(): Boolean {
            if (released) return false
            released = true
            scheduledDrains--
            return true
        }

        fun onCompletion(cause: Throwable?) {
            if (cause != null && claimRetryIfNeeded(this)) {
                launchDrain()
            }
        }
    }

    private fun claimRetryIfNeeded(slot: DrainSlot): Boolean = synchronized(immediateTasksLock) {
        claimRetryIfNeededLocked(slot)
    }

    private fun claimRetryIfNeededLocked(slot: DrainSlot): Boolean {
        if (!slot.releaseLocked()) return false
        return if (piggybacked && scheduledDrains == 0 && immediateTasks.isNotEmpty) {
            piggybacked = false
            scheduledDrains++
            true
        } else {
            false
        }
    }

    private fun launchDrain(
        forceDispatch: Boolean = false,
        isNestedBackup: Boolean = false,
        hasRollback: Boolean = false,
        rollbackSeq: Long = 0L,
    ) {
        var canRollback = hasRollback
        var primaryFailure: Throwable? = null
        while (true) {
            val slot = DrainSlot()
            var enteredCoroutineLaunch = false
            try {
                val effectiveForceDispatch =
                    forceDispatch || isNestedBackup || shouldForceDispatchOnCurrentThread()
                enteredCoroutineLaunch = true
                val job = launchDrainCoroutine(slot, effectiveForceDispatch, isNestedBackup)
                if (job.isCancelled) {
                    if (!claimRetryIfNeeded(slot)) break
                    canRollback = false
                    continue
                }
                job.invokeOnCompletion { cause ->
                    slot.onCompletion(cause)
                }
                break
            } catch (e: Throwable) {
                var rolledBack = false
                val shouldRetry = synchronized(immediateTasksLock) {
                    if (canRollback && immediateTasks.rollback(rollbackSeq)) {
                        rolledBack = true
                        primaryFailure = e
                        if (immediateTasks.isEmpty) {
                            piggybacked = false
                        }
                    }
                    canRollback = false
                    claimRetryIfNeededLocked(slot)
                }
                if (!rolledBack && !enteredCoroutineLaunch && e !is CancellationException) {
                    handleCoroutineException(scope.coroutineContext, e)
                }
                if (shouldRetry) continue
                break
            }
        }
        primaryFailure?.let { throw it }
    }

    private fun launchDrainCoroutine(
        slot: DrainSlot,
        forceDispatch: Boolean,
        isNestedBackup: Boolean,
    ): Job {
        // yield() only dispatches through a DispatchedContinuation; a custom
        // non-dispatcher ContinuationInterceptor already intercepts CoroutineStart.DEFAULT.
        val useUndispatchedYield =
            forceDispatch &&
                scope.coroutineContext[ContinuationInterceptor] is CoroutineDispatcher
        val launchingThreadId = if (useUndispatchedYield) getCurrentThreadId() else NO_THREAD_ID
        var isLaunchingOnCurrentStack = true
        var needsDefaultRelaunch = false
        val previousLaunchingNestedBackup = isLaunchingNestedBackup
        if (isNestedBackup) isLaunchingNestedBackup = true
        var job = try {
            scope.launch(
                start = if (useUndispatchedYield) {
                    CoroutineStart.UNDISPATCHED
                } else {
                    CoroutineStart.DEFAULT
                }
            ) {
                if (useUndispatchedYield) {
                    yield()
                    if (
                        !isNestedBackup &&
                        getCurrentThreadId() == launchingThreadId &&
                        isLaunchingOnCurrentStack
                    ) {
                        // yield() returned without suspending asynchronously (e.g.
                        // Dispatchers.Unconfined with an empty unconfined queue); relaunch
                        // with DEFAULT so an active unconfined loop trampolines in FIFO order.
                        needsDefaultRelaunch = true
                        return@launch
                    }
                }
                drainImmediateTasksOnce(slot)
            }
        } finally {
            isLaunchingOnCurrentStack = false
            if (isNestedBackup) isLaunchingNestedBackup = previousLaunchingNestedBackup
        }
        if (useUndispatchedYield && job.isCompleted && job.isCancelled) {
            var yieldFailure: Throwable? = null
            job.invokeOnCompletion { cause ->
                if (cause != null && cause !is CancellationException) {
                    yieldFailure = cause
                }
            }
            yieldFailure?.let { throw it }
        }
        if (needsDefaultRelaunch) {
            job = scope.launch(start = CoroutineStart.DEFAULT) {
                drainImmediateTasksOnce(slot)
            }
        }
        return job
    }

    private fun drainImmediateTasksOnce(slot: DrainSlot) {
        synchronized(runLock) {
            if (isLaunchingNestedBackup) {
                synchronized(immediateTasksLock) {
                    slot.releaseLocked()
                }
                return
            }

            val previousRunThreadId = performingRunThreadId
            val wasPerformingRun = previousRunThreadId != NO_THREAD_ID
            val currentThreadId = getCurrentThreadId()
            val endSeq: Long
            var task: Runnable?
            var shouldScheduleNestedBackup = false
            var drainDepthRegistered = false

            // Lock order is always runLock -> immediateTasksLock. Pop one task at a time up to
            // endSeq instead of swapping out the queue so nested flush()/scene.render() still sees
            // remaining tasks, while tasks dispatched during this drain wait for the next turn.
            synchronized(immediateTasksLock) {
                slot.releaseLocked()
                piggybacked = false
                endSeq = immediateTasks.currentEndSeq
                task = immediateTasks.removeFirst()
                if (task != null) {
                    immediateTasks.beginDrain(endSeq)
                    drainDepthRegistered = true
                    performingRunThreadId = currentThreadId
                    if (wasPerformingRun && scheduledDrains == 0 && immediateTasks.isNotEmpty) {
                        scheduledDrains++
                        shouldScheduleNestedBackup = true
                    }
                }
            }

            var currentTask = task ?: return

            val scopeContext = scope.coroutineContext
            try {
                if (shouldScheduleNestedBackup) {
                    launchDrain(forceDispatch = true, isNestedBackup = true)
                }

                while (true) {
                    try {
                        currentTask.run()
                    } catch (_: CancellationException) {
                    } catch (e: Throwable) {
                        handleCoroutineException(scopeContext, e)
                    }

                    val nextTask = synchronized(immediateTasksLock) {
                        val next = immediateTasks.removeFirstBefore(endSeq)
                        if (immediateTasks.isEmpty) {
                            piggybacked = false
                        }
                        if (next == null) {
                            immediateTasks.endDrain()
                            drainDepthRegistered = false
                        }
                        next
                    }
                    currentTask = nextTask ?: return
                }
            } finally {
                if (drainDepthRegistered) {
                    synchronized(immediateTasksLock) {
                        immediateTasks.endDrain()
                    }
                }
                performingRunThreadId = previousRunThreadId
            }
        }
    }

    /**
     * Whether the dispatcher has immediate tasks pending.
     */
    fun hasImmediateTasks(): Boolean {
        // Fast path reads volatile performingRunThreadId; when idle, re-check under
        // immediateTasksLock because drainImmediateTasksOnce() pops tasks and publishes
        // performingRunThreadId atomically.
        return performingRunThreadId != NO_THREAD_ID ||
            synchronized(immediateTasksLock) {
                immediateTasks.isNotEmpty || performingRunThreadId != NO_THREAD_ID
            }
    }

    /**
     * Whether the dispatcher has delayed tasks pending.
     */
    fun hasDelayedTasks() = synchronized(delayedTasksLock) { delayedTasks.isNotEmpty() }

    /**
     * Perform all scheduled tasks and wait for the tasks which are already
     * performing in the [scope].
     */
    fun flush() = performRun {
        // Run tasks until they're empty in order to execute even ones that are added by the tasks
        // pending at the start
        while (true) {
            val task = synchronized(immediateTasksLock) {
                val next = immediateTasks.removeFirst()
                if (immediateTasks.isEmpty) {
                    piggybacked = false
                }
                next
            } ?: return@performRun

            task.run()
        }
    }

    // the lock is needed to be certain that all tasks will be completed after `flush` method
    private fun performRun(body: () -> Unit) = synchronized(runLock) {
        val previousRunThreadId = performingRunThreadId
        try {
            performingRunThreadId = getCurrentThreadId()
            body()
        } finally {
            performingRunThreadId = previousRunThreadId
        }
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        val handle = scheduleDelayedTask(
            timeMillis = timeMillis,
            task = Runnable {
                continuation.resume(
                    value = Unit,
                    onCancellation = null as ((cause: Throwable, value: Unit, context: CoroutineContext) -> Unit)?)
            }
        )
        continuation.invokeOnCancellation { handle.dispose() }
    }

    override fun invokeOnTimeout(
        timeMillis: Long,
        block: Runnable,
        context: CoroutineContext
    ): DisposableHandle = scheduleDelayedTask(timeMillis, block)

    /**
     * Runs [task] after [timeMillis] in [scope], tracking it in [delayedTasks] until it runs or the
     * returned handle is disposed.
     */
    private fun scheduleDelayedTask(timeMillis: Long, task: Runnable): DisposableHandle {
        // A new instance for each call, so that removing it from delayedTasks removes only this task
        synchronized(delayedTasksLock) {
            delayedTasks.add(task)
        }
        val handle = postDelayed(timeMillis) {
            performRun {
                val isTaskAlive = synchronized(delayedTasksLock) {
                    delayedTasks.remove(task)
                }
                if (isTaskAlive) {
                    task.run()
                }
            }
        }

        return DisposableHandle {
            handle.dispose()
            synchronized(delayedTasksLock) {
                delayedTasks.remove(task)
            }
        }
    }

    private fun postDelayed(timeMillis: Long, block: () -> Unit): DisposableHandle {
        // Schedule directly on the scope dispatcher's timer when it has one. Launching a coroutine
        // and cancelling it when the handle is disposed would resume it with a
        // CancellationException, and throwing is expensive, especially on Kotlin/Native.
        val scopeContext = scope.coroutineContext
        val scopeDelay = scopeContext[ContinuationInterceptor] as? Delay
        return if (scopeDelay != null) {
            val runTaskHandlingExceptions = Runnable {
                // Report exceptions the same way a coroutine launched in the scope would
                try {
                    block()
                } catch (_: CancellationException) {
                } catch (e: Throwable) {
                    handleCoroutineException(scopeContext, e)
                }
            }
            scopeDelay.invokeOnTimeout(timeMillis, runTaskHandlingExceptions, scopeContext)
        } else {
            val job = scope.launch {
                @Suppress("ConvertLongToDuration")
                kotlinx.coroutines.delay(timeMillis)
                block()
            }
            DisposableHandle { job.cancel(DelayedTaskCancellationException) }
        }
    }
}

/**
 * FIFO immediate-task queue with O(1) sequence-indexed rollback tombstones.
 *
 * Not thread-safe on its own; callers must hold [FlushCoroutineDispatcher.immediateTasksLock].
 * Null tombstones mark tasks rolled back after a synchronous throw from the host dispatcher,
 * preserving sequence offsets for active drains until trimmed from the head or tail.
 */
private class ImmediateTaskQueue {
    private val tasks = ArrayDeque<Runnable?>()
    var size = 0
        private set
    private var enqueueSeq = 0L
    private var dequeueSeq = 0L
    private var activeDrainDepth = 0
    private var activeDrainMaxEndSeq = 0L

    val isEmpty: Boolean
        get() = size == 0

    val isNotEmpty: Boolean
        get() = size > 0

    val currentEndSeq: Long
        get() = enqueueSeq

    fun enqueue(task: Runnable): Long {
        val seq = enqueueSeq++
        tasks.addLast(task)
        size++
        return seq
    }

    fun removeFirst(): Runnable? {
        trimLeadingTombstones()
        if (tasks.isEmpty()) return null
        val task = tasks.removeFirst()
        dequeueSeq++
        size--
        trimLeadingTombstones()
        return task
    }

    fun removeFirstBefore(endSeq: Long): Runnable? {
        if (dequeueSeq - endSeq >= 0L) return null
        return removeFirst()
    }

    fun beginDrain(endSeq: Long) {
        if (activeDrainDepth == 0 || endSeq - activeDrainMaxEndSeq > 0L) {
            activeDrainMaxEndSeq = endSeq
        }
        activeDrainDepth++
    }

    fun endDrain() {
        if (--activeDrainDepth == 0) {
            trimTrailingTombstones()
        }
    }

    fun rollback(taskSeq: Long): Boolean {
        val offset = taskSeq - dequeueSeq
        if (offset < 0L || offset >= tasks.size) return false
        val index = offset.toInt()
        if (tasks[index] == null) return false
        tasks[index] = null
        size--
        if (size == 0) {
            tasks.clear()
            dequeueSeq = enqueueSeq
        } else {
            trimLeadingTombstones()
            trimTrailingTombstones()
        }
        return true
    }

    private fun trimLeadingTombstones() {
        while (tasks.isNotEmpty() && tasks.first() == null) {
            tasks.removeFirst()
            dequeueSeq++
        }
    }

    private fun trimTrailingTombstones() {
        val minEnqueueSeq = if (activeDrainDepth == 0) dequeueSeq else activeDrainMaxEndSeq
        while (
            tasks.isNotEmpty() &&
            tasks.last() == null &&
            enqueueSeq - minEnqueueSeq > 0L
        ) {
            tasks.removeLast()
            enqueueSeq--
        }
    }
}

private const val NO_THREAD_ID = -1L

// Reuse a pre-created exception to avoid capturing a new stack trace on every cancellation.
private val DelayedTaskCancellationException =
    CancellationException("FlushCoroutineDispatcher delayed task was cancelled")
