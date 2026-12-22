/*
 * Copyright 2022 The Android Open Source Project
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

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

class FlushCoroutineDispatcherTest {

    @Test
    fun all_tasks_should_run_with_flush() = runTest {
        val dispatcher = FlushCoroutineDispatcher(this)

        val actualNumbers = mutableListOf<Int>()
        launch(dispatcher) {
            yield()
            actualNumbers.add(1)
            yield()
            yield()
            actualNumbers.add(2)
            yield()
            yield()
            yield()
            actualNumbers.add(3)
        }

        while (dispatcher.hasImmediateTasks()) {
            dispatcher.flush()
        }

        assertEquals(listOf(1, 2, 3), actualNumbers)
    }

    @Test
    fun tasks_should_run_even_without_flush() = runTest {
        val dispatcher = FlushCoroutineDispatcher(this)

        val actualNumbers = mutableListOf<Int>()
        launch(dispatcher) {
            yield()
            actualNumbers.add(1)
            yield()
            yield()
            actualNumbers.add(2)
            yield()
            yield()
            yield()
            actualNumbers.add(3)
        }

        testScheduler.advanceUntilIdle()

        assertEquals(listOf(1, 2, 3), actualNumbers)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun delayed_tasks_are_cancelled() = runTest {
        val coroutineScope = CoroutineScope(Dispatchers.Unconfined)
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)
        val job = launch(dispatcher) {
            delay(1.days)
        }
        assertTrue(dispatcher.hasDelayedTasks())
        job.cancel()
        assertFalse(
            dispatcher.hasDelayedTasks(),
            "FlushCoroutineDispatcher has a delayed task that has been cancelled"
        )
    }

    @Test
    fun delayed_tasks_are_cancelled_when_job_is_cancelled_before_delaying_coroutine_is_run() = runTest {
        // Verify that the task is removed from `delayedTasks` even if the job is cancelled
        // before the coroutine launched by `FlushCoroutineDispatcher.scheduleResumeAfterDelay`
        // starts running.

        // To test this, we create a special coroutine dispatcher that conditionally ignores the
        // block it is asked to dispatch. We then use it to avoid dispatching the coroutine
        // launched in `FlushCoroutineDispatcher.scheduleResumeAfterDelay`.
        var ignoreDispatch = false
        val ignoreDelayedTaskLaunchCoroutineDispatcher = object: CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (!ignoreDispatch) {
                    block.run()
                }
            }
        }
        val coroutineScope = CoroutineScope(ignoreDelayedTaskLaunchCoroutineDispatcher)
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)
        val job = launch(dispatcher) {
            ignoreDispatch = true
            delay(1.days)
        }
        // Needed because the cancellation notification is itself dispatched with the coroutine
        // dispatcher. Additionally, it's needed *before* the assertion, because if the assertion
        // fails while ignoreDispatch is true, the cancellation of the coroutine will be ignored and
        // the test will be stuck.
        ignoreDispatch = false
        assertTrue(dispatcher.hasDelayedTasks())
        job.cancel()
        assertFalse(
            actual = dispatcher.hasDelayedTasks(),
            message = "FlushCoroutineDispatcher has a delayed task that has been cancelled"
        )
    }

    @OptIn(InternalCoroutinesApi::class)
    @Test
    fun delayed_task_exceptions_are_forwarded_to_scope_exception_handler() = runTest {
        var timeoutBlock: Runnable? = null
        val timerDispatcher = object : CoroutineDispatcher(), Delay {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()

            override fun scheduleResumeAfterDelay(
                timeMillis: Long,
                continuation: CancellableContinuation<Unit>
            ) = Unit

            override fun invokeOnTimeout(
                timeMillis: Long,
                block: Runnable,
                context: CoroutineContext
            ): DisposableHandle {
                timeoutBlock = block
                return DisposableHandle { }
            }
        }
        var handledException: Throwable? = null
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handledException = e }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(timerDispatcher + exceptionHandler))

        val exception = IllegalStateException("Test exception")
        dispatcher.invokeOnTimeout(1, Runnable { throw exception }, EmptyCoroutineContext)
        timeoutBlock!!.run()

        assertEquals(exception, handledException)
        assertFalse(dispatcher.hasDelayedTasks())
    }

    @Test
    fun timeout_follows_scope_dispatcher_time() = runTest {
        val dispatcher = FlushCoroutineDispatcher(this)
        var timedOut = false
        launch(dispatcher) {
            withTimeoutOrNull(100_000.milliseconds) { awaitCancellation() }
            timedOut = true
        }

        assertFalse(timedOut, "Timeout fired immediately")
        testScheduler.advanceTimeBy(99_999.milliseconds)
        testScheduler.runCurrent()
        assertFalse(timedOut, "Timeout fired before its deadline")
        testScheduler.advanceTimeBy(2.milliseconds)
        testScheduler.runCurrent()
        assertTrue(timedOut, "Timeout didn't fire after its deadline")
    }

    @Test
    fun timeout_tasks_are_cancelled() = runTest {
        val coroutineScope = CoroutineScope(Dispatchers.Unconfined)
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)
        val job = launch(dispatcher) {
            withTimeout(1.days) { awaitCancellation() }
        }
        assertTrue(dispatcher.hasDelayedTasks())
        job.cancel()
        assertFalse(
            dispatcher.hasDelayedTasks(),
            "FlushCoroutineDispatcher has a timeout task that has been cancelled"
        )
    }

    @Test
    fun timeout_tasks_are_removed_when_block_completes() = runTest {
        val coroutineScope = CoroutineScope(Dispatchers.Unconfined)
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)
        val channel = Channel<Unit>(capacity = 1)
        val job = launch(dispatcher) {
            withTimeout(1.days) { channel.receive() }
        }
        assertTrue(dispatcher.hasDelayedTasks())
        channel.trySend(Unit)
        job.join()
        assertFalse(
            dispatcher.hasDelayedTasks(),
            "FlushCoroutineDispatcher has a timeout task whose block has completed"
        )
    }

    @Test
    fun duplicate_identical_tasks_are_executed() = runTest {
        val tasks = mutableListOf<Runnable>()
        val controlledCoroutineDispatcher = object: CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                tasks.add(block)
            }
        }

        val coroutineScope = CoroutineScope(controlledCoroutineDispatcher)
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)
        var executionCount = 0
        val block = Runnable { executionCount++ }
        dispatcher.dispatch(EmptyCoroutineContext, block)
        dispatcher.dispatch(EmptyCoroutineContext, block)
        for (task in tasks) {
            task.run()
        }

        assertEquals(2, executionCount)
    }

    @Test
    fun blocked_task_becomes_immediate_when_unblocked() = runTest {
        val dispatcher = FlushCoroutineDispatcher(this)
        val channel = Channel<Unit>(capacity = 1)
        launch(dispatcher) {
            channel.receive()
        }
        testScheduler.advanceTimeBy(1.milliseconds)
        assertFalse(dispatcher.hasImmediateTasks())
        assertFalse(dispatcher.hasDelayedTasks())
        channel.trySend(Unit)
        assertTrue(dispatcher.hasImmediateTasks())
    }

    private class QueueingDispatcher : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }
        fun runNext() = tasks.removeFirst().run()
    }

    @Test
    fun multiple_dispatches_are_coalesced_into_bounded_host_dispatches() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val executed = mutableListOf<Int>()
        repeat(100) { i ->
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { executed.add(i) })
        }

        // At most 2 host drains (1 primary + 1 backup for nested event loops) for 100 dispatches
        assertEquals(2, host.tasks.size)
        host.runNext()
        assertEquals((0 until 100).toList(), executed)
        assertFalse(dispatcher.hasImmediateTasks())

        // Remaining backup drain exits as a no-op
        assertEquals(1, host.tasks.size)
        host.runNext()
        assertTrue(host.tasks.isEmpty())
    }

    @Test
    fun single_dispatch_does_not_schedule_backup_drain() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        var ran = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { ran = true })
        assertEquals(1, host.tasks.size)

        host.runNext()
        assertTrue(ran)
        assertTrue(host.tasks.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun nested_flush_during_drain_runs_remaining_queued_tasks_before_returning() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        var hasTasksAfterNestedFlush = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("start")
            dispatcher.flush()
            hasTasksAfterNestedFlush = dispatcher.hasImmediateTasks()
            log.add("end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("B") })

        host.runNext()
        assertEquals(listOf("start", "B", "end"), log)
        assertTrue(hasTasksAfterNestedFlush)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun dispatch_during_drain_schedules_next_host_turn() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("first")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("second")
            })
        })

        assertEquals(1, host.tasks.size)
        host.runNext()
        assertEquals(listOf("first"), log)
        assertEquals(1, host.tasks.size)

        host.runNext()
        assertEquals(listOf("first", "second"), log)
        assertTrue(host.tasks.isEmpty())
    }

    @Test
    fun dispatch_after_flush_reuses_pending_host_drain_and_recovers_afterward() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("A") })
        assertEquals(1, host.tasks.size)

        dispatcher.flush()
        assertEquals(listOf("A"), log)
        assertFalse(dispatcher.hasImmediateTasks())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("B") })
        assertEquals(1, host.tasks.size)

        host.runNext()
        assertEquals(listOf("A", "B"), log)
        assertTrue(host.tasks.isEmpty())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("C") })
        assertEquals(1, host.tasks.size)
        host.runNext()
        assertEquals(listOf("A", "B", "C"), log)
    }

    @Test
    fun empty_host_drain_after_flush_allows_subsequent_dispatch() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("A") })
        assertEquals(1, host.tasks.size)

        dispatcher.flush()
        assertEquals(listOf("A"), log)

        // Pending host drain runs on an empty queue and must decrement scheduledDrains
        host.runNext()
        assertFalse(dispatcher.hasImmediateTasks())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("B") })
        assertEquals(1, host.tasks.size)
        host.runNext()
        assertEquals(listOf("A", "B"), log)
    }

    @Test
    fun immediate_task_exception_does_not_drop_remaining_tasks_or_wedge_dispatcher() {
        val host = QueueingDispatcher()
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val expected = IllegalStateException("boom")
        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { throw expected })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("second") })

        assertEquals(2, host.tasks.size)
        host.runNext()
        assertEquals(listOf<Throwable>(expected), handled)
        assertEquals(listOf("second"), log)

        // Drain the pending backup task so the next dispatch starts fresh
        host.runNext()
        assertTrue(host.tasks.isEmpty())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("third") })
        assertEquals(1, host.tasks.size)
        host.runNext()
        assertEquals(listOf("second", "third"), log)
    }

    @Test
    fun reentrant_dispatch_on_synchronous_dispatcher_preserves_batch_and_running_state() {
        val syncDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                block.run()
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(syncDispatcher))

        val log = mutableListOf<String>()
        var hasTasksAfterInnerDispatch = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("outer-start")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("inner")
            })
            hasTasksAfterInnerDispatch = dispatcher.hasImmediateTasks()
            log.add("outer-end")
        })

        assertEquals(listOf("outer-start", "inner", "outer-end"), log)
        assertTrue(hasTasksAfterInnerDispatch)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun nested_backup_drain_pumps_third_task_through_two_nested_loops() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            // Simulate first nested event loop pumping the 2nd host drain
            host.runNext()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T2-start")
            // Simulate second nested event loop pumping the nested backup drain for T3
            host.runNext()
            log.add("T2-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T3")
        })

        assertEquals(2, host.tasks.size)
        host.runNext()
        assertEquals(listOf("T1-start", "T2-start", "T3", "T2-end", "T1-end"), log)
        assertTrue(host.tasks.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun synchronous_nested_backup_drain_does_not_reorder_batch() {
        var runImmediately = false
        val queued = ArrayDeque<Runnable>()
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (runImmediately) block.run() else queued.addLast(block)
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            runImmediately = true
            // Pump L2 re-entrantly while T3 is still queued and host executes inline
            queued.removeFirst().run()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })

        assertEquals(2, queued.size)
        queued.removeFirst().run()

        assertEquals(listOf("T1-start", "T2", "T3", "T1-end"), log)
        assertTrue(queued.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun dispatch_coalesces_with_non_dispatcher_continuation_interceptor() {
        var interceptCount = 0
        val delegate = QueueingDispatcher()
        val customInterceptor = object : AbstractCoroutineContextElement(
            ContinuationInterceptor
        ), ContinuationInterceptor {
            override fun <T> interceptContinuation(
                continuation: Continuation<T>
            ): Continuation<T> {
                interceptCount++
                return delegate.interceptContinuation(continuation)
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(customInterceptor))

        val log = mutableListOf<Int>()
        repeat(10) { i ->
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add(i) })
        }

        assertEquals(2, interceptCount)
        assertEquals(2, delegate.tasks.size)
        delegate.runNext()
        assertEquals((0 until 10).toList(), log)
        assertFalse(dispatcher.hasImmediateTasks())
        delegate.runNext()
        assertTrue(delegate.tasks.isEmpty())
    }

    @Test
    fun flush_exception_preserves_remaining_tasks_and_does_not_rerun_throwing_task() {
        val host = QueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        var firstCalls = 0
        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            firstCalls++
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("nested") })
            throw IllegalStateException("boom")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("second") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("third") })

        assertFailsWith<IllegalStateException> {
            dispatcher.flush()
        }
        assertEquals(1, firstCalls)
        assertTrue(dispatcher.hasImmediateTasks())

        dispatcher.flush()
        assertEquals(1, firstCalls)
        assertEquals(listOf("second", "third", "nested"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun nested_dispatch_on_unconfined_dispatcher_preserves_order_and_running_state() {
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(Dispatchers.Unconfined))

        val log = mutableListOf<String>()
        var hasTasksAfterInnerDispatches = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("outer-start")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("inner-1") })
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("inner-2") })
            hasTasksAfterInnerDispatches = dispatcher.hasImmediateTasks()
            log.add("outer-end")
        })

        // Dispatchers.Unconfined trampolines nested launches to run FIFO after the active task
        assertEquals(listOf("outer-start", "outer-end", "inner-1", "inner-2"), log)
        assertTrue(hasTasksAfterInnerDispatches)
        assertFalse(dispatcher.hasImmediateTasks())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("after") })
        assertEquals(listOf("outer-start", "outer-end", "inner-1", "inner-2", "after"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun cancelled_pending_drains_retry_when_newer_task_piggybacked() {
        val queued = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.addLast(context to block)
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T1") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })

        assertEquals(2, queued.size)
        repeat(2) {
            val (context, block) = queued.removeFirst()
            context[Job]!!.cancel()
            block.run()
        }

        // Second cancelled drain observes piggybacked T3 and schedules a single retry drain
        assertEquals(1, queued.size)
        queued.removeFirst().second.run()
        assertEquals(listOf("T1", "T2", "T3"), log)
        assertTrue(queued.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())

        // Cancelling a retry drain with no newer arrival must not spin
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T4") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T5") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T6") })
        assertEquals(2, queued.size)
        repeat(2) {
            val (context, block) = queued.removeFirst()
            context[Job]!!.cancel()
            block.run()
        }
        assertEquals(1, queued.size)
        val (retryContext, retryBlock) = queued.removeFirst()
        retryContext[Job]!!.cancel()
        retryBlock.run()
        assertTrue(queued.isEmpty())

        dispatcher.flush()
        assertEquals(listOf("T1", "T2", "T3", "T4", "T5", "T6"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun piggybacked_task_runs_when_an_older_drain_and_a_newer_drain_are_cancelled() {
        for (reverse in listOf(false, true)) {
            val rejected = mutableListOf<() -> Unit>()
            val accepted = mutableListOf<Runnable>()
            var rejecting = true
            val host = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (rejecting) {
                        rejected.add {
                            context[Job]!!.cancel()
                            block.run()
                        }
                    } else {
                        accepted.add(block)
                    }
                }
            }
            val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))
            val log = mutableListOf<String>()
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("A") })
            dispatcher.flush()
            rejecting = false
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("B") })
            rejecting = true
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("C") })
            rejecting = false

            assertEquals(2, rejected.size)
            (if (reverse) rejected.asReversed() else rejected).forEach { it() }
            assertEquals(1, accepted.size, "reverse=$reverse")
            accepted.toList().forEach { it.run() }
            assertEquals(listOf("A", "B", "C"), log, "reverse=$reverse")
            assertFalse(dispatcher.hasImmediateTasks(), "reverse=$reverse")
        }
    }
}
