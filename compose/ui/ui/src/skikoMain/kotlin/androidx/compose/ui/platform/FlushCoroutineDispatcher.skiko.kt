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
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.handleCoroutineException
import kotlinx.coroutines.launch

/**
 * Dispatcher with the ability to immediately perform (flush) all pending tasks.
 * Without a flush all tasks are dispatched in the dispatcher provided by [scope]
 */
@OptIn(InternalCoroutinesApi::class)
internal class FlushCoroutineDispatcher(
    scope: CoroutineScope
) : CoroutineDispatcher(), Delay {
    // Dispatcher should always be alive, even if Job is cancelled. Otherwise coroutines which
    // use this dispatcher won't be properly cancelled.
    // TODO replace it by scope.coroutineContext[CoroutineDispatcher] when it will be no longer experimental
    private val scope = CoroutineScope(scope.coroutineContext.minusKey(Job))
    private var immediateTasks = ArrayDeque<Runnable>()
    private val delayedTasks = ArrayDeque<Runnable>()
    private val immediateTasksLock = makeSynchronizedObject()
    private val delayedTasksLock = makeSynchronizedObject()
    private var immediateTasksSwap = ArrayDeque<Runnable>()
    @Volatile
    private var isPerformingRun = false
    private val runLock = makeSynchronizedObject()

    override fun isDispatchNeeded(context: CoroutineContext): Boolean {
        val dispatcher = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
        return dispatcher?.isDispatchNeeded(context) ?: true
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(immediateTasksLock) {
            immediateTasks.add(block)
        }
        scope.launch {
            performRun {
                val isTaskAlive = synchronized(immediateTasksLock) {
                    immediateTasks.remove(block)
                }
                if (isTaskAlive) {
                    block.run()
                }
            }
        }
    }

    /**
     * Whether the dispatcher has immediate tasks pending.
     */
    fun hasImmediateTasks() = isPerformingRun ||
        synchronized(immediateTasksLock) { immediateTasks.isNotEmpty() }

    /**
     * Whether the dispatcher has delayed tasks pending.
     */
    fun hasDelayedTasks() = synchronized(delayedTasksLock) { delayedTasks.isNotEmpty() }

    /**
     * Perform all scheduled tasks and wait for the tasks which are already
     * performing in the [scope].
     */
    fun flush() = performRun {
        // Run tasks until they're empty in order to executed even ones that are added by the tasks
        // pending at the start
        while (true) {
            synchronized(immediateTasksLock) {
                if (immediateTasks.isEmpty())
                    return@performRun

                val tmp = immediateTasksSwap
                immediateTasksSwap = immediateTasks
                immediateTasks = tmp
            }

            immediateTasksSwap.forEach(Runnable::run)
            immediateTasksSwap.clear()
        }
    }

    // the lock is needed to be certain that all tasks will be completed after `flush` method
    private fun performRun(body: () -> Unit) = synchronized(runLock) {
        try {
            isPerformingRun = true
            body()
        } finally {
            isPerformingRun = false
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

// Reuse a pre-created exception to avoid capturing a new stack trace on every cancellation.
private val DelayedTaskCancellationException =
    CancellationException("FlushCoroutineDispatcher delayed task was cancelled")
