/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.compose.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.FrameChoreographer
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.runUIKitInstrumentedTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.Foundation.NSTimeInterval
import platform.UIKit.UIWindow
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

class FrameChoreographerTest {

    @Test
    fun testIsIdleWhenContentIsIdle() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")

        val listener = CountingListener()
        choreographer.addListener(listener)
        try {
            settleChoreographer()

            val ticksBefore = listener.displayLinkCount
            delay(100)
            assertEquals(
                ticksBefore,
                listener.displayLinkCount,
                "Choreographer should not tick while content is idle"
            )
        } finally {
            choreographer.removeListener(listener)
        }
    }

    @Test
    fun testChoreographerIsCreatedPerWindow() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")

        val anotherWindow = UIWindow()
        val anotherChoreographer = FrameChoreographer.choreographerForWindow(anotherWindow)
        try {
            assertNotSame(
                choreographer,
                anotherChoreographer,
                "Each window must get its own choreographer"
            )
            assertSame(
                anotherChoreographer,
                FrameChoreographer.choreographerForWindow(anotherWindow),
                "The choreographer must be reused for the same window"
            )
        } finally {
            anotherChoreographer.dispose()
        }
    }

    @Test
    fun testCompositionEffectsUseWindowMotionDurationScale() = runUIKitInstrumentedTest {
        var scaleFactor: Float? = null
        setContent {
            LaunchedEffect(Unit) {
                scaleFactor = coroutineContext[MotionDurationScale]?.scaleFactor
            }
        }
        waitForIdle()

        val effectScaleFactor =
            assertNotNull(scaleFactor, "MotionDurationScale is missing in the effect context")
        assertEquals(1f / UIKitInstrumentedTest.TestsAnimationSpeed, effectScaleFactor, 1e-6f)
    }

    @Test
    fun testOngoingInteractionEventsKeepChoreographerTicking() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")

        val listener = CountingListener()
        choreographer.addListener(listener)
        val activitiesHandler = choreographer.createActivitiesHandler()
        try {
            settleChoreographer()

            val ticksBefore = listener.displayLinkCount
            activitiesHandler.onActivitiesStarted()
            waitUntil("Choreographer should keep ticking during interaction") {
                listener.displayLinkCount > ticksBefore + 3
            }

            activitiesHandler.onActivitiesEnded()
            settleChoreographer()

            val ticksAfterStop = listener.displayLinkCount
            delay(100)
            assertEquals(
                ticksAfterStop,
                listener.displayLinkCount,
                "Choreographer should pause after interaction ends"
            )
        } finally {
            activitiesHandler.dispose()
            choreographer.removeListener(listener)
        }
    }

    @Test
    fun testDisplayLinkAndOutOfFrameCallbacksArePaired() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")

        val listener = CountingListener()
        choreographer.addListener(listener)
        val activitiesHandler = choreographer.createActivitiesHandler()
        try {
            activitiesHandler.onActivitiesStarted()
            waitUntil("Both callbacks should be delivered while ticking") {
                listener.displayLinkCount > 3 && listener.outOfFrameCount > 3
            }
            activitiesHandler.onActivitiesEnded()
            settleChoreographer()

            // Each display-link tick schedules exactly one out-of-frame callback, so the counts
            // must stay within a single in-flight frame of each other.
            assertTrue(
                listener.displayLinkCount - listener.outOfFrameCount <= 1,
                "out-of-frame callbacks (${listener.outOfFrameCount}) should track display-link " +
                    "callbacks (${listener.displayLinkCount})"
            )
        } finally {
            activitiesHandler.dispose()
            choreographer.removeListener(listener)
        }
    }

    @Test
    fun testRemovedListenerStopsReceivingCallbacks() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")
        val activitiesHandler = choreographer.createActivitiesHandler()

        val listener = CountingListener()
        choreographer.addListener(listener)
        activitiesHandler.onActivitiesStarted()
        waitUntil("Listener should receive callbacks while registered") {
            listener.displayLinkCount > 3
        }

        choreographer.removeListener(listener)
        val ticksAfterRemoval = listener.displayLinkCount

        // Keep the choreographer ticking, but the removed listener must not observe more ticks.
        delay(100)
        activitiesHandler.onActivitiesEnded()
        assertEquals(
            ticksAfterRemoval,
            listener.displayLinkCount,
            "Removed listener should not receive further callbacks"
        )
    }

    @Test
    fun testPerformOutsideFrameUpdateRunsImmediatelyOutsideFrame() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")
        settleChoreographer()

        val log = mutableListOf<String>()
        log += "before"
        choreographer.runNonReentrantOrDispatch { log += "action" }
        log += "after"

        assertEquals(listOf("before", "action", "after"), log)
    }

    @Test
    fun testPerformOutsideFrameUpdateIsDeferredUntilFrameEnds() = runUIKitInstrumentedTest {
        val log = mutableListOf<String>()
        var isTriggered by mutableStateOf(false)
        setContent {
            Box(Modifier.fillMaxSize())
            if (isTriggered) {
                // Side effects are applied by the recomposer inside the frame
                SideEffect {
                    log += "effectStart"
                    frameChoreographer?.runNonReentrantOrDispatch { log += "action" }
                    log += "effectEnd"
                }
            }
        }
        val choreographer = frameChoreographer
        assertNotNull(choreographer, "frameChoreographer is null")
        settleChoreographer()

        isTriggered = true
        waitUntil("Deferred action should be performed after the frame") {
            log.contains("action")
        }

        assertEquals(listOf("effectStart", "effectEnd", "action"), log)
    }

    @Test
    fun testVoteFrameRateAppliesCoalescedVotesWithoutNextTick() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }
        val choreographer = assertNotNull(frameChoreographer, "frameChoreographer is null")
        settleChoreographer()
        assertTrue(choreographer.isDisplayLinkPaused)

        val listener = CountingListener()
        choreographer.addListener(listener)
        try {
            choreographer.voteFrameRate(frameRate = 30f, frameRateCategory = 0f)
            waitUntil { choreographer.preferredFramesPerSecond == 30L }

            choreographer.voteFrameRate(frameRate = 45f, frameRateCategory = 0f)
            choreographer.voteFrameRate(frameRate = 30f, frameRateCategory = 0f)
            waitUntil { choreographer.preferredFramesPerSecond == 45L }

            assertEquals(0, listener.displayLinkCount)
            assertTrue(choreographer.isDisplayLinkPaused)
        } finally {
            choreographer.removeListener(listener)
        }
    }

    @Test
    fun testDisposeSkipsPendingFrameRateUpdateAndRemainingListeners() = runUIKitInstrumentedTest {
        setContent { Box(Modifier.fillMaxSize()) }

        val windowScene = assertNotNull(appDelegate.window()?.windowScene)
        val anotherWindow = UIWindow(windowScene = windowScene)
        val anotherChoreographer = FrameChoreographer.choreographerForWindow(anotherWindow)
        val initialFps = anotherChoreographer.preferredFramesPerSecond
        assertNotEquals(30L, initialFps)
        assertNotEquals(15L, initialFps)

        var outOfFrameAfterDisposeCount = 0
        var didDrainMainQueueAfterDispose = false
        val secondListener = CountingListener()
        val disposingListener = object : FrameChoreographer.Listener {
            override fun onDisplayLinkTick() {
                anotherChoreographer.voteFrameRate(frameRate = 30f, frameRateCategory = 0f)
                anotherChoreographer.dispose()
                anotherChoreographer.voteFrameRate(frameRate = 15f, frameRateCategory = 0f)
                dispatch_async(dispatch_get_main_queue()) {
                    didDrainMainQueueAfterDispose = true
                }
            }

            override fun onOutOfFrame(
                lastFrameTimestamp: NSTimeInterval,
                targetTimestamp: NSTimeInterval
            ) {
                outOfFrameAfterDisposeCount++
            }
        }

        try {
            anotherChoreographer.addListener(disposingListener)
            anotherChoreographer.addListener(secondListener)
            anotherChoreographer.requestFrame()
            waitUntil { didDrainMainQueueAfterDispose }

            assertEquals(initialFps, anotherChoreographer.preferredFramesPerSecond)
            assertEquals(0, outOfFrameAfterDisposeCount)
            assertEquals(0, secondListener.displayLinkCount)
            assertEquals(0, secondListener.outOfFrameCount)
        } finally {
            FrameChoreographer.disposeForWindow(anotherWindow)
        }
    }

    private fun UIKitInstrumentedTest.settleChoreographer() {
        waitForIdle()
        delay(100)
    }
}

private class CountingListener : FrameChoreographer.Listener {
    var displayLinkCount = 0
        private set
    var outOfFrameCount = 0
        private set

    override fun onDisplayLinkTick() {
        displayLinkCount++
    }

    override fun onOutOfFrame(lastFrameTimestamp: NSTimeInterval, targetTimestamp: NSTimeInterval) {
        outOfFrameCount++
    }
}
