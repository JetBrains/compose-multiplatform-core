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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.use
import java.awt.EventQueue
import java.awt.SecondaryLoop
import java.awt.Toolkit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Exchanger
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.skiko.MainUIDispatcher

class DesktopFlushCoroutineDispatcherTest {
    // we can't write this test in skikoTest because we can't wait blocking on JS target.
    @Test
    fun flushing_in_another_thread() = runBlocking {
        val actualNumbers = mutableListOf<Int>()
        lateinit var dispatcher: FlushCoroutineDispatcher
        val random = Random(123)

        withContext(Dispatchers.Default) {
            dispatcher = FlushCoroutineDispatcher(this)

            val addJob = launch(dispatcher) {
                repeat(10000) {
                    actualNumbers.add(it)
                    repeat(random.nextInt(5)) {
                        yield()
                    }
                }
            }

            launch {
                while (addJob.isActive) {
                    dispatcher.flush()
                    yield()
                }
            }
        }

        assertEquals((0 until 10000).toList(), actualNumbers)
        assertFalse(dispatcher.hasImmediateTasks())
    }

    // Needs JVM APIs to test (and can't test in a single-threaded (JS) environment anyway)
    @Test
    fun has_tasks_while_performing_run() = runTest {
        val coroutineScope = CoroutineScope(Executors.newSingleThreadExecutor().asCoroutineDispatcher())
        val dispatcher = FlushCoroutineDispatcher(coroutineScope)

        val jobExchanger = Exchanger<Unit>()
        launch(dispatcher) {
            jobExchanger.exchange(Unit)
            jobExchanger.exchange(Unit)
        }

        try {
            jobExchanger.exchange(Unit)  // Wait for the task to run
            assertTrue(dispatcher.hasImmediateTasks(), "hasTasks == false while executing tasks")
        } finally {
            // Allow the task to complete, even if `assertTrue` threw an exception
            jobExchanger.exchange(Unit)
        }
    }

    @Test
    fun concurrent_dispatches_across_threads_execute_every_task_once() = runBlocking {
        val hostExecutor = Executors.newSingleThreadExecutor()
        try {
            val dispatcher = FlushCoroutineDispatcher(
                CoroutineScope(hostExecutor.asCoroutineDispatcher())
            )
            val threads = 4
            val perThread = 1000
            val total = threads * perThread
            val counts = AtomicIntegerArray(total)
            val allDone = CountDownLatch(total)

            withContext(Dispatchers.Default) {
                val producers = List(threads) { threadIndex ->
                    launch {
                        val base = threadIndex * perThread
                        repeat(perThread) { i ->
                            val id = base + i
                            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                                counts.incrementAndGet(id)
                                allDone.countDown()
                            })
                        }
                    }
                }
                launch {
                    while (producers.any { it.isActive }) {
                        dispatcher.flush()
                        yield()
                    }
                }
            }

            assertTrue(allDone.await(10, TimeUnit.SECONDS), "Not all dispatched tasks completed")
            dispatcher.flush()
            for (id in 0 until total) {
                assertEquals(1, counts.get(id), "Task $id executed ${counts.get(id)} times")
            }
            assertFalse(dispatcher.hasImmediateTasks())
        } finally {
            hostExecutor.shutdownNow()
        }
    }

    @Test
    fun concurrent_dispatches_without_flush_execute_every_task_exactly_once() = runBlocking {
        suspend fun verifyWithoutFlush(hostDispatcher: CoroutineDispatcher) {
            val dispatcher = FlushCoroutineDispatcher(CoroutineScope(hostDispatcher))
            val threads = 4
            val perThread = 1000
            val total = threads * perThread
            val counts = AtomicIntegerArray(total)
            val allDone = CountDownLatch(total)

            withContext(Dispatchers.Default) {
                repeat(threads) { threadIndex ->
                    launch {
                        val base = threadIndex * perThread
                        repeat(perThread) { i ->
                            val id = base + i
                            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                                counts.incrementAndGet(id)
                                allDone.countDown()
                            })
                        }
                    }
                }
            }

            assertTrue(allDone.await(10, TimeUnit.SECONDS), "Not all dispatched tasks completed")
            val settleDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (dispatcher.hasImmediateTasks() && System.nanoTime() < settleDeadline) {
                Thread.yield()
            }
            assertFalse(
                dispatcher.hasImmediateTasks(),
                "hasImmediateTasks() did not settle to false after all tasks completed"
            )
            for (id in 0 until total) {
                assertEquals(1, counts.get(id), "Task $id executed ${counts.get(id)} times")
            }
        }

        val singleThreadExecutor = Executors.newSingleThreadExecutor()
        try {
            verifyWithoutFlush(singleThreadExecutor.asCoroutineDispatcher())
        } finally {
            singleThreadExecutor.shutdownNow()
        }
        verifyWithoutFlush(Dispatchers.Default)
    }

    @Test
    fun nested_scene_render_inside_drain_flushes_remaining_batch_tasks() = runTest {
        val host = StandardTestDispatcher(testScheduler)
        val color = mutableStateOf(Color.Red)
        lateinit var scope: CoroutineScope
        ImageComposeScene(4, 4, coroutineContext = host) {
            scope = rememberCoroutineScope()
            Box(Modifier.fillMaxSize().background(color.value))
        }.use { scene ->
            fun pixel(time: Long): Color {
                val image = scene.render(time)
                return try {
                    image.toComposeImageBitmap().toPixelMap()[1, 1]
                } finally {
                    image.close()
                }
            }

            assertEquals(Color.Red, pixel(1L))
            testScheduler.runCurrent()

            val nextPixel = scope.async {
                assertEquals(Color.Blue, color.value)
                pixel(2L)
            }
            color.value = Color.Blue
            testScheduler.runCurrent()

            assertEquals(Color.Blue, nextPixel.await())
        }
    }

    @Test
    fun previously_queued_coroutine_can_exit_swing_secondary_loop() {
        val scope = CoroutineScope(FlushCoroutineDispatcher(CoroutineScope(MainUIDispatcher)))
        val result = CompletableFuture<String>()
        try {
            EventQueue.invokeAndWait {
                val loop = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
                var exitReason = "loop not started"
                scope.launch {
                    EventQueue.invokeLater {
                        if (loop.exit()) exitReason = "fallback"
                    }
                    loop.enter()
                    result.complete(exitReason)
                }
                scope.launch {
                    if (loop.exit()) exitReason = "second coroutine"
                }
            }

            assertEquals("second coroutine", result.get(5, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun two_level_nested_swing_secondary_loop_works_with_immediate_dispatcher() {
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(Dispatchers.Main.immediate))
        val edtBlocked = CountDownLatch(1)
        val releaseEdt = CountDownLatch(1)
        val loop1Ref = AtomicReference<SecondaryLoop?>()
        val loop2Ref = AtomicReference<SecondaryLoop?>()
        val result = CompletableFuture<List<String>>()
        val trace = mutableListOf<String>()

        try {
            // Hold EDT so all three off-EDT dispatches coalesce before the first drain starts.
            EventQueue.invokeLater {
                edtBlocked.countDown()
                releaseEdt.await(5, TimeUnit.SECONDS)
            }
            assertTrue(edtBlocked.await(5, TimeUnit.SECONDS))

            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                val loop1 = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
                loop1Ref.set(loop1)
                trace.add("T1-enter-loop1")
                loop1.enter()
                trace.add("T1-after-loop1")
                result.complete(trace.toList())
            })
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                val loop2 = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
                loop2Ref.set(loop2)
                trace.add("T2-enter-loop2")
                EventQueue.invokeLater {
                    if (loop2.exit()) trace.add("fallback-loop2")
                }
                loop2.enter()
                if (loop1Ref.get()?.exit() == true) trace.add("T2-exit-loop1")
            })
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                if (loop2Ref.get()?.exit() == true) trace.add("T3-exit-loop2")
            })

            releaseEdt.countDown()
            assertEquals(
                listOf(
                    "T1-enter-loop1",
                    "T2-enter-loop2",
                    "T3-exit-loop2",
                    "T2-exit-loop1",
                    "T1-after-loop1"
                ),
                result.get(5, TimeUnit.SECONDS)
            )
        } finally {
            releaseEdt.countDown()
            loop2Ref.get()?.exit()
            loop1Ref.get()?.exit()
        }
    }

    @Test
    fun rejected_executor_drains_do_not_leak_scheduled_drain_slots() {
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue())
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(executor.asCoroutineDispatcher()))
        val workerStarted = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        val workerThread = AtomicReference<Thread?>()

        try {
            val blocker = executor.submit {
                workerThread.set(Thread.currentThread())
                workerStarted.countDown()
                releaseWorker.await()
            }
            assertTrue(workerStarted.await(5, TimeUnit.SECONDS))

            val queuedCount = AtomicInteger(0)
            repeat(3) {
                dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                    queuedCount.incrementAndGet()
                })
            }

            releaseWorker.countDown()
            blocker.get(5, TimeUnit.SECONDS)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var workerIdle = false
            while (System.nanoTime() < deadline) {
                if (
                    executor.activeCount == 0 &&
                    workerThread.get()?.state == Thread.State.WAITING
                ) {
                    workerIdle = true
                    break
                }
                Thread.yield()
            }
            assertTrue(workerIdle, "Timed out waiting for executor worker thread to become idle")

            dispatcher.flush()
            assertEquals(3, queuedCount.get())

            val freshTaskRan = CountDownLatch(1)
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                freshTaskRan.countDown()
            })
            assertTrue(
                freshTaskRan.await(5, TimeUnit.SECONDS),
                "Fresh task did not run automatically after rejected executor drains"
            )
        } finally {
            releaseWorker.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun reentrant_dispatch_before_swing_secondary_loop_on_immediate_dispatcher_does_not_deadlock() {
        val dispatcher = FlushCoroutineDispatcher(CoroutineScope(Dispatchers.Main.immediate))
        val edtBlocked = CountDownLatch(1)
        val releaseEdt = CountDownLatch(1)
        val loopRef = AtomicReference<SecondaryLoop?>()
        val result = CompletableFuture<List<String>>()
        val trace = mutableListOf<String>()

        try {
            EventQueue.invokeLater {
                edtBlocked.countDown()
                releaseEdt.await(5, TimeUnit.SECONDS)
            }
            assertTrue(edtBlocked.await(5, TimeUnit.SECONDS))

            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                trace.add("T1-before-dispatch")
                dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                    trace.add("T3")
                })
                val loop = Toolkit.getDefaultToolkit().systemEventQueue.createSecondaryLoop()
                loopRef.set(loop)
                trace.add("T1-enter-loop")
                loop.enter()
                trace.add("T1-after-loop")
                result.complete(trace.toList())
            })
            dispatcher.dispatch(EmptyCoroutineContext, Runnable {
                if (loopRef.get()?.exit() == true) {
                    trace.add("T2-exit-loop")
                } else {
                    trace.add("T2-missed-loop")
                }
            })

            releaseEdt.countDown()
            assertEquals(
                listOf("T1-before-dispatch", "T1-enter-loop", "T2-exit-loop", "T3", "T1-after-loop"),
                result.get(5, TimeUnit.SECONDS)
            )
        } finally {
            releaseEdt.countDown()
            loopRef.get()?.exit()
        }
    }
}
