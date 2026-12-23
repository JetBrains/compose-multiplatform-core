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

    private class ImmediateQueueingDispatcher : CoroutineDispatcher() {
        var immediate = false
        val tasks = ArrayDeque<Runnable>()

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = !immediate

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runNext() = tasks.removeFirst().run()
    }

    @Test
    fun reentrant_dispatch_during_drain_on_immediate_dispatcher_defers_to_next_host_turn() {
        val host = ImmediateQueueingDispatcher()
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        var logRightAfterReentrantDispatch: List<String>? = null

        // Enqueue T1 and T2 from off the host thread so two host drains are queued.
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("T3")
            })
            logRightAfterReentrantDispatch = log.toList()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T2")
        })

        assertEquals(2, host.tasks.size)

        // Execute on the host thread where isDispatchNeeded == false.
        host.immediate = true
        host.runNext()

        assertEquals(listOf("T1-start"), logRightAfterReentrantDispatch)
        assertEquals(listOf("T1-start", "T1-end", "T2"), log)
        assertTrue(dispatcher.hasImmediateTasks())

        // T3 runs on the next host turn rather than inline inside T1.
        host.runNext()
        assertEquals(listOf("T1-start", "T1-end", "T2", "T3"), log)
        while (host.tasks.isNotEmpty()) {
            host.runNext()
        }
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun reentrant_dispatch_during_flush_on_immediate_dispatcher_propagates_exception_and_preserves_queue() {
        val host = ImmediateQueueingDispatcher()
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val expected = IllegalStateException("boom")
        val log = mutableListOf<String>()

        // Enqueue T1 off-thread (1 pending host drain), then flush() on the immediate host thread.
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                throw expected
            })
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("T3")
            })
            log.add("T1-end")
        })

        host.immediate = true
        val thrown = assertFailsWith<IllegalStateException> {
            dispatcher.flush()
        }
        assertEquals(expected, thrown)
        assertTrue(handled.isEmpty(), "Flush task exception was swallowed into handler: $handled")
        assertEquals(listOf("T1-start", "T1-end"), log)
        assertTrue(dispatcher.hasImmediateTasks())

        // Remaining task T3 is still queued and can be drained by the pending host turn.
        host.runNext()
        assertEquals(listOf("T1-start", "T1-end", "T3"), log)
        while (host.tasks.isNotEmpty()) {
            host.runNext()
        }
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun nested_backup_drain_works_with_non_dispatcher_continuation_interceptor() {
        val hostQueue = ArrayDeque<() -> Unit>()
        val customInterceptor = object : AbstractCoroutineContextElement(
            ContinuationInterceptor
        ), ContinuationInterceptor {
            override fun <T> interceptContinuation(
                continuation: Continuation<T>
            ): Continuation<T> = object : Continuation<T> {
                override val context: CoroutineContext
                    get() = continuation.context

                override fun resumeWith(result: Result<T>) {
                    hostQueue.addLast { continuation.resumeWith(result) }
                }
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(customInterceptor))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            hostQueue.removeFirst().invoke()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T2-start")
            assertTrue(hostQueue.isNotEmpty(), "Backup drain was not queued on custom interceptor")
            hostQueue.removeFirst().invoke()
            log.add("T2-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T3")
        })

        assertEquals(2, hostQueue.size)
        hostQueue.removeFirst().invoke()
        assertEquals(listOf("T1-start", "T2-start", "T3", "T2-end", "T1-end"), log)
        assertTrue(hostQueue.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun delayed_task_exception_without_scope_delay_does_not_cancel_dispatcher_scope() {
        val host = QueueingDispatcher()
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val expected = IllegalStateException("timer boom")
        dispatcher.invokeOnTimeout(0L, Runnable { throw expected }, EmptyCoroutineContext)
        assertEquals(1, host.tasks.size)
        host.runNext()

        assertEquals(listOf<Throwable>(expected), handled)
        assertFalse(dispatcher.hasDelayedTasks())

        var ranImmediateAfterFailure = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            ranImmediateAfterFailure = true
        })
        assertEquals(1, host.tasks.size)
        host.runNext()
        assertTrue(ranImmediateAfterFailure)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_host_dispatch_rolls_back_task_without_leaving_zombie_continuation() {
        var rejecting = true
        val queued = ArrayDeque<Runnable>()
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (rejecting) {
                    throw IllegalStateException("host rejected")
                }
                queued.addLast(block)
            }
        }
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))
        val clientScope = CoroutineScope(dispatcher + Job() + exceptionHandler)

        var zombieRan = false
        assertFailsWith<IllegalStateException> {
            clientScope.launch {
                zombieRan = true
            }
        }
        assertFalse(dispatcher.hasImmediateTasks())
        handled.clear()

        rejecting = false
        var healthyRan = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            healthyRan = true
        })
        dispatcher.flush()
        while (queued.isNotEmpty()) {
            queued.removeFirst().run()
        }

        assertFalse(zombieRan)
        assertTrue(healthyRan)
        assertTrue(handled.isEmpty(), "Zombie continuation triggered fatal coroutine error: $handled")
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_host_dispatch_retries_piggybacked_task_without_spinning_on_persistent_failure() {
        val queued = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        var throwOnDispatch = false
        var onThrowingDispatch: (() -> Unit)? = null
        var dispatchAttempts = 0
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchAttempts++
                if (throwOnDispatch) {
                    onThrowingDispatch?.invoke()
                    throw IllegalStateException("host rejected")
                }
                queued.addLast(context to block)
            }
        }
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val log = mutableListOf<String>()
        // T1 schedules Drain #1.
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T1") })
        assertEquals(1, queued.size)

        // T2 tries to schedule Drain #2, which throws after T3 piggybacks and Drain #1 cancels.
        throwOnDispatch = true
        onThrowingDispatch = {
            onThrowingDispatch = null
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })
            val (ctx1, block1) = queued.removeFirst()
            ctx1[Job]!!.cancel()
            block1.run()
            // Host recovers before Drain #2's catch block launches the piggybacked retry.
            throwOnDispatch = false
        }

        assertFailsWith<IllegalStateException> {
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2-zombie") })
        }

        // Retry drain must be scheduled for T1 and piggybacked T3, without running rolled-back T2.
        assertEquals(1, queued.size)
        queued.removeFirst().second.run()
        assertEquals(listOf("T1", "T3"), log)
        assertEquals(1, handled.size)
        assertFalse(dispatcher.hasImmediateTasks())

        // Now verify persistent failure on the retry drain does not spin infinitely.
        log.clear()
        handled.clear()
        dispatchAttempts = 0
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T4") })
        assertEquals(1, queued.size)

        throwOnDispatch = true
        onThrowingDispatch = {
            onThrowingDispatch = null
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T6") })
            val (ctx1, block1) = queued.removeFirst()
            ctx1[Job]!!.cancel()
            block1.run()
            // Keep throwOnDispatch = true so the retry drain also throws!
        }

        val primaryFailure = IllegalStateException("primary failure")
        assertFailsWith<IllegalStateException> {
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("T5-zombie")
                throw primaryFailure
            })
        }
        // 1 initial drain (T4) + 1 failing drain (T5) + 1 failing retry (for T4/T6) = 3 attempts total.
        assertEquals(3, dispatchAttempts)
        assertEquals(2, handled.size)

        dispatcher.flush()
        assertEquals(listOf("T4", "T6"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_host_dispatch_does_not_remove_newer_duplicate_runnable_after_flush() {
        val queued = ArrayDeque<Runnable>()
        var failFirstDispatch = true
        lateinit var dispatcher: FlushCoroutineDispatcher
        var executionCount = 0
        val duplicateTask = Runnable { executionCount++ }
        val handled = mutableListOf<Throwable>()

        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (failFirstDispatch) {
                    failFirstDispatch = false
                    // Simulate concurrent flush() running the first occurrence, followed by a
                    // second dispatch of the exact same Runnable instance before launch throws.
                    dispatcher.flush()
                    dispatcher.dispatch(EmptyCoroutineContext, duplicateTask)
                    throw IllegalStateException("host rejected first drain")
                }
                queued.addLast(block)
            }
        }
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        // First occurrence already executed via flush(), so dispatch() must not throw to caller.
        dispatcher.dispatch(EmptyCoroutineContext, duplicateTask)
        assertEquals(1, executionCount)
        assertEquals(1, handled.size)
        assertEquals(1, queued.size)

        queued.removeFirst().run()
        assertEquals(2, executionCount)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_host_dispatch_after_concurrent_flush_ran_coroutine_does_not_cancel_running_job() =
        runTest {
            val queued = ArrayDeque<Runnable>()
            var failSecondDrain = false
            lateinit var dispatcher: FlushCoroutineDispatcher
            val handled = mutableListOf<Throwable>()

            val host = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (failSecondDrain) {
                        failSecondDrain = false
                        // Concurrent flush() already started the coroutine before Drain #2 throws.
                        dispatcher.flush()
                        throw IllegalStateException("host rejected second drain")
                    }
                    queued.addLast(block)
                }
            }
            val hostHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
            dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + hostHandler))

            // Occupy Drain #1 so the next launch schedules Drain #2.
            var firstRan = false
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { firstRan = true })
            assertEquals(1, queued.size)

            val gate = Channel<Unit>(capacity = 1)
            var started = false
            var completedNormally = false
            val clientScope = CoroutineScope(dispatcher + Job())
            failSecondDrain = true
            val launchedJob = clientScope.launch {
                started = true
                gate.receive()
                completedNormally = true
            }

            assertTrue(firstRan)
            assertTrue(started)
            assertTrue(launchedJob.isActive, "Running coroutine was cancelled by late drain throw")
            assertEquals(1, handled.size)

            gate.trySend(Unit)
            dispatcher.flush()
            while (queued.isNotEmpty()) {
                queued.removeFirst().run()
            }

            assertTrue(completedNormally)
            assertFalse(launchedJob.isCancelled)
            assertFalse(dispatcher.hasImmediateTasks())
        }

    @Test
    fun cancelled_drain_completion_retry_when_host_throws_does_not_wrap_completion_exception() {
        val drainTasks = mutableListOf<Pair<Job, Runnable>>()
        var throwOnDispatch = false
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (throwOnDispatch) {
                    throw IllegalStateException("host closed")
                }
                drainTasks.add(context[Job]!! to block)
            }
        }
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T1") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })
        assertEquals(2, drainTasks.size)

        // Cancel Drain #1, then transition host to throwing before Drain #2 cancels asynchronously.
        drainTasks[0].first.cancel()
        drainTasks[0].second.run()
        throwOnDispatch = true
        drainTasks[1].first.cancel()
        drainTasks[1].second.run()

        // Retry failure must be reported once directly, never wrapped in CompletionHandlerException.
        assertEquals(1, handled.size)
        assertTrue(handled.single() is IllegalStateException, "Unexpected exception: $handled")

        dispatcher.flush()
        assertEquals(listOf("T1", "T2", "T3"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_is_dispatch_needed_on_reentrant_dispatch_rolls_back_task_and_releases_slot() {
        var failIsDispatchNeeded = false
        val queued = ArrayDeque<Runnable>()
        val host = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext): Boolean {
                if (failIsDispatchNeeded) {
                    throw IllegalStateException("Main dispatcher unavailable")
                }
                return true
            }

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queued.addLast(block)
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host))

        val log = mutableListOf<String>()
        // Enqueue T1 (scheduledDrains = 1), then inside flush() enqueue T2 (piggybacks on Drain #1)
        // and T3-zombie (schedules Drain #2, triggering shouldForceDispatchOnCurrentThread()).
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1")
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
            failIsDispatchNeeded = true
            assertFailsWith<IllegalStateException> {
                dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3-zombie") })
            }
            failIsDispatchNeeded = false
        })

        dispatcher.flush()
        assertEquals(listOf("T1", "T2"), log)
        assertFalse(dispatcher.hasImmediateTasks())

        // Release the empty pending Drain #1, then verify no scheduledDrains slot leaked.
        queued.removeFirst().run()
        assertTrue(queued.isEmpty())

        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T4") })
        assertEquals(1, queued.size)
        queued.removeFirst().run()
        assertEquals(listOf("T1", "T2", "T4"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_nested_backup_retry_on_synchronous_host_does_not_reorder_batch() {
        val queued = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        var failNextBackupAndSwitchInline = false
        var runInline = false
        lateinit var dispatcher: FlushCoroutineDispatcher
        val log = mutableListOf<String>()

        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (failNextBackupAndSwitchInline) {
                    failNextBackupAndSwitchInline = false
                    // Enqueue T4 (scheduledDrains = 2) and piggybacked T5, cancel T4's drain so
                    // the failing nested backup observes scheduledDrains == 0 && piggybacked.
                    dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T4") })
                    dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T5") })
                    val (ctx4, block4) = queued.removeLast()
                    ctx4[Job]!!.cancel()
                    block4.run()
                    runInline = true
                    throw IllegalStateException("backup dispatch failed")
                }
                if (runInline) {
                    block.run()
                } else {
                    queued.addLast(context to block)
                }
            }
        }
        val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
        dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            failNextBackupAndSwitchInline = true
            // Pump nested Drain #2 while T3 is still queued.
            queued.removeFirst().second.run()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })

        assertEquals(2, queued.size)
        queued.removeFirst().second.run()
        dispatcher.flush()

        assertEquals(listOf("T1-start", "T2", "T3", "T1-end", "T4", "T5"), log)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun repeated_throwing_host_dispatches_behind_queued_task_preserve_order_and_recover() {
        var throwOnDispatch = false
        val queued = ArrayDeque<Runnable>()
        val host = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (throwOnDispatch) {
                    throw IllegalStateException("host unavailable")
                }
                queued.addLast(block)
            }
        }
        val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("head") })
        assertEquals(1, queued.size)

        throwOnDispatch = true
        repeat(100) { i ->
            assertFailsWith<IllegalStateException> {
                dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("failed-$i") })
            }
        }

        throwOnDispatch = false
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("tail") })
        assertEquals(2, queued.size)

        queued.removeFirst().run()
        assertEquals(listOf("head", "tail"), log)
        queued.removeFirst().run()
        assertTrue(queued.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @Test
    fun throwing_reentrant_dispatch_on_immediate_dispatcher_rolls_back_and_preserves_batch_boundary() {
        var throwOnDispatch = false
        val host = object : CoroutineDispatcher() {
            var immediate = false
            val tasks = ArrayDeque<Runnable>()

            override fun isDispatchNeeded(context: CoroutineContext): Boolean = !immediate

            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (throwOnDispatch) {
                    throw IllegalStateException("immediate host rejected")
                }
                tasks.addLast(block)
            }
        }
        val handled = mutableListOf<Throwable>()
        val exceptionHandler = CoroutineExceptionHandler { _, e -> handled.add(e) }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(host + exceptionHandler))

        val log = mutableListOf<String>()
        // Queue T1 and T2 off-thread (endSeq = 2 for Drain #1, 2 drains scheduled).
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1")
            // Inside Drain #1 (scheduledDrains == 1), dispatch failing T3_bad, then healthy T4.
            throwOnDispatch = true
            assertFailsWith<IllegalStateException> {
                dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3-zombie") })
            }
            throwOnDispatch = false
            dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T4") })
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T2")
        })

        host.immediate = true
        host.tasks.removeFirst().run()

        // Drain #1 must execute T1 and T2, skip rolled-back T3-zombie, and leave T4 for next turn.
        assertEquals(listOf("T1", "T2"), log)
        assertEquals(1, handled.size)
        assertTrue(handled.single() is IllegalStateException)
        assertTrue(dispatcher.hasImmediateTasks())

        host.tasks.removeFirst().run()
        assertEquals(listOf("T1", "T2", "T4"), log)
        while (host.tasks.isNotEmpty()) {
            host.tasks.removeFirst().run()
        }
        assertFalse(dispatcher.hasImmediateTasks())
    }

    @OptIn(InternalCoroutinesApi::class)
    @Test
    fun reentrant_dispatch_from_delayed_task_on_unconfined_dispatcher_executes_task() {
        val log = mutableListOf<String>()

        // Delayed callback on Unconfined runs performRun without an active Unconfined event loop.
        val timerDispatcher = object : CoroutineDispatcher(), Delay {
            var scheduledTimeout: Runnable? = null
            override fun isDispatchNeeded(context: CoroutineContext): Boolean = false
            override fun dispatch(context: CoroutineContext, block: Runnable) =
                Dispatchers.Unconfined.dispatch(context, block)
            override fun scheduleResumeAfterDelay(
                timeMillis: Long,
                continuation: CancellableContinuation<Unit>
            ) = Unit
            override fun invokeOnTimeout(
                timeMillis: Long,
                block: Runnable,
                context: CoroutineContext
            ): DisposableHandle {
                scheduledTimeout = block
                return DisposableHandle { }
            }
        }
        val unconfinedTimerDispatcher = FlushCoroutineDispatcher(CoroutineScope(timerDispatcher))
        unconfinedTimerDispatcher.invokeOnTimeout(1L, Runnable {
            log.add("delayed-start")
            unconfinedTimerDispatcher.dispatch(EmptyCoroutineContext, Runnable {
                log.add("immediate-from-delayed")
            })
            log.add("delayed-end")
        }, EmptyCoroutineContext)

        timerDispatcher.scheduledTimeout!!.run()
        assertEquals(
            listOf("delayed-start", "immediate-from-delayed", "delayed-end"),
            log
        )
        assertFalse(unconfinedTimerDispatcher.hasImmediateTasks())
    }

    @Test
    fun synchronous_non_dispatcher_continuation_interceptor_nested_backup_does_not_reorder_batch() {
        var runImmediately = false
        val hostQueue = ArrayDeque<() -> Unit>()
        val customInterceptor = object : AbstractCoroutineContextElement(
            ContinuationInterceptor
        ), ContinuationInterceptor {
            override fun <T> interceptContinuation(
                continuation: Continuation<T>
            ): Continuation<T> = object : Continuation<T> {
                override val context: CoroutineContext
                    get() = continuation.context

                override fun resumeWith(result: Result<T>) {
                    if (runImmediately) {
                        continuation.resumeWith(result)
                    } else {
                        hostQueue.addLast { continuation.resumeWith(result) }
                    }
                }
            }
        }
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(customInterceptor))

        val log = mutableListOf<String>()
        dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            log.add("T1-start")
            runImmediately = true
            hostQueue.removeFirst().invoke()
            log.add("T1-end")
        })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T2") })
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { log.add("T3") })

        assertEquals(2, hostQueue.size)
        hostQueue.removeFirst().invoke()
        assertEquals(listOf("T1-start", "T2", "T3", "T1-end"), log)
        assertTrue(hostQueue.isEmpty())
        assertFalse(dispatcher.hasImmediateTasks())
    }
}
