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
    // Dispatcher should always be alive, even if Job is cancelled. Otherwise coroutines which
    // use this dispatcher won't be properly cancelled.
    // TODO replace it by scope.coroutineContext[CoroutineDispatcher] when it will be no longer experimental
    private val scope = CoroutineScope(scope.coroutineContext.minusKey(Job))
    private val immediateTasks = ArrayDeque<Runnable>()
    private val delayedTasks = ArrayDeque<Runnable>()
    private val immediateTasksLock = makeSynchronizedObject()
    private val delayedTasksLock = makeSynchronizedObject()
    private var immediateTasksEnqueueSeq = 0L
    private var immediateTasksDequeueSeq = 0L
    private var scheduledDrains = 0
    // A task without its own host post still needs a retry if all pending drains fail.
    private var piggybacked = false
    private var isLaunchingNestedBackup = false
    @Volatile
    private var isPerformingRun = false
    private val runLock = makeSynchronizedObject()

    override fun isDispatchNeeded(context: CoroutineContext): Boolean {
        val dispatcher = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
        return dispatcher?.isDispatchNeeded(context) ?: true
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        var shouldSchedule = false
        synchronized(immediateTasksLock) {
            immediateTasks.add(block)
            immediateTasksEnqueueSeq++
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
            launchDrain()
        }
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
            if (cause != null) {
                if (claimRetryIfNeeded(this)) launchDrain()
            }
        }
    }

    private fun claimRetryIfNeeded(slot: DrainSlot): Boolean = synchronized(immediateTasksLock) {
        if (!slot.releaseLocked()) return false
        if (piggybacked && scheduledDrains == 0 && immediateTasks.isNotEmpty()) {
            piggybacked = false
            scheduledDrains++
            true
        } else {
            false
        }
    }

    private fun launchDrain(forceDispatch: Boolean = false) {
        while (true) {
            val slot = DrainSlot()
            try {
                // forceDispatch is used for nested-loop backups (e.g. 2-level Swing SecondaryLoop
                // on Dispatchers.Main.immediate): UNDISPATCHED + yield() forces an async host post
                // instead of running inline, while isLaunchingNestedBackup guards sync dispatchers.
                if (forceDispatch) isLaunchingNestedBackup = true
                val job = try {
                    scope.launch(
                        start = if (forceDispatch) {
                            CoroutineStart.UNDISPATCHED
                        } else {
                            CoroutineStart.DEFAULT
                        }
                    ) {
                        if (forceDispatch) yield()
                        drainImmediateTasksOnce(slot)
                    }
                } finally {
                    if (forceDispatch) isLaunchingNestedBackup = false
                }
                if (job.isCancelled) {
                    if (!claimRetryIfNeeded(slot)) return
                    continue
                }
                job.invokeOnCompletion { cause ->
                    slot.onCompletion(cause)
                }
                return
            } catch (e: Throwable) {
                synchronized(immediateTasksLock) {
                    slot.releaseLocked()
                }
                throw e
            }
        }
    }

    private fun drainImmediateTasksOnce(slot: DrainSlot) {
        synchronized(runLock) {
            if (isLaunchingNestedBackup) {
                synchronized(immediateTasksLock) {
                    slot.releaseLocked()
                }
                return
            }

            val wasPerformingRun = isPerformingRun
            val endSeq: Long
            var task: Runnable?
            var shouldScheduleNestedBackup = false

            // Lock order is always runLock -> immediateTasksLock. Pop one task at a time up to
            // endSeq instead of swapping out the queue so nested flush()/scene.render() still sees
            // remaining tasks, while tasks dispatched during this drain wait for the next turn.
            synchronized(immediateTasksLock) {
                slot.releaseLocked()
                piggybacked = false
                endSeq = immediateTasksEnqueueSeq
                task = removeFirstImmediateTaskLocked()
                if (task != null) {
                    isPerformingRun = true
                    if (wasPerformingRun && scheduledDrains == 0 && immediateTasks.isNotEmpty()) {
                        scheduledDrains++
                        shouldScheduleNestedBackup = true
                    }
                }
            }

            var currentTask = task ?: return

            val scopeContext = scope.coroutineContext
            try {
                if (shouldScheduleNestedBackup) {
                    try {
                        launchDrain(forceDispatch = true)
                    } catch (_: CancellationException) {
                    } catch (e: Throwable) {
                        handleCoroutineException(scopeContext, e)
                    }
                }

                while (true) {
                    try {
                        currentTask.run()
                    } catch (_: CancellationException) {
                    } catch (e: Throwable) {
                        handleCoroutineException(scopeContext, e)
                    }

                    currentTask = synchronized(immediateTasksLock) {
                        if (immediateTasksDequeueSeq - endSeq >= 0L) {
                            return
                        }
                        removeFirstImmediateTaskLocked() ?: return
                    }
                }
            } finally {
                isPerformingRun = wasPerformingRun
            }
        }
    }

    /**
     * Whether the dispatcher has immediate tasks pending.
     */
    fun hasImmediateTasks(): Boolean {
        // Fast path reads volatile isPerformingRun; when false, re-check under immediateTasksLock
        // because drainImmediateTasksOnce() takes tasks and sets isPerformingRun atomically.
        return isPerformingRun ||
            synchronized(immediateTasksLock) { immediateTasks.isNotEmpty() || isPerformingRun }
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
                removeFirstImmediateTaskLocked()
            } ?: return@performRun

            task.run()
        }
    }

    // the lock is needed to be certain that all tasks will be completed after `flush` method
    private fun performRun(body: () -> Unit) = synchronized(runLock) {
        val wasPerformingRun = isPerformingRun
        try {
            isPerformingRun = true
            body()
        } finally {
            isPerformingRun = wasPerformingRun
        }
    }

    private fun removeFirstImmediateTaskLocked(): Runnable? {
        val task = immediateTasks.removeFirstOrNull() ?: return null
        if (immediateTasks.isEmpty()) piggybacked = false
        immediateTasksDequeueSeq++
        return task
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

// Reuse a pre-created exception to avoid capturing a new stack trace on every cancellation.
private val DelayedTaskCancellationException =
    CancellationException("FlushCoroutineDispatcher delayed task was cancelled")
