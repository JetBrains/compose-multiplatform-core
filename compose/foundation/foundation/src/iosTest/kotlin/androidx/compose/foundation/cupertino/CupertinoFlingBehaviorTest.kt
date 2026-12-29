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

package androidx.compose.foundation.cupertino

import androidx.compose.animation.core.DecayAnimation
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DefaultFlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeWithVelocity
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CupertinoFlingBehaviorTest {

    @Test
    fun decaySpec_nonNegativeDurationAndZeroBelowThreshold() {
        for (density in listOf(Density(1f), Density(2f), Density(3f))) {
            val spec = CupertinoScrollDecayAnimationSpec(density)
            val expectedThreshold = 10f * density.density
            assertEquals(expectedThreshold, spec.absVelocityThreshold, 0.001f)

            val subThresholdVelocities = listOf(
                0f,
                0.75f,
                1f,
                expectedThreshold * 0.5f,
                expectedThreshold,
                -0.75f,
                -expectedThreshold,
            )
            for (velocity in subThresholdVelocities) {
                assertEquals(0L, spec.getDurationNanos(0f, velocity), "velocity=$velocity")
                assertEquals(100f, spec.getTargetValue(100f, velocity), 0.0001f, "velocity=$velocity")
            }

            var previousDuration = 0L
            val startSpeed = expectedThreshold.toInt() + 1
            for (speed in startSpeed..10_000 step 19) {
                val velocity = speed.toFloat()
                val duration = spec.getDurationNanos(0f, velocity)
                assertTrue(duration > 0L, "Expected positive duration for velocity=$velocity, got $duration")
                assertTrue(duration >= previousDuration, "Duration must increase monotonically")
                assertEquals(duration, spec.getDurationNanos(0f, -velocity))
                previousDuration = duration
            }
        }
    }

    @Test
    fun decaySpec_finalFrameTargetValueMatchesValueAtDuration() {
        for (density in listOf(Density(1f), Density(2f), Density(3f))) {
            val spec = CupertinoScrollDecayAnimationSpec(density)
            for (speedDpPerSec in listOf(30f, 150f, 300f, 1000f, -30f, -300f, -1000f)) {
                val initialVelocity = speedDpPerSec * density.density
                val initialValue = 125f
                val durationNanos = spec.getDurationNanos(initialValue, initialVelocity)
                val valueAtDuration = spec.getValueFromNanos(durationNanos, initialValue, initialVelocity)
                val targetValue = spec.getTargetValue(initialValue, initialVelocity)
                assertEquals(valueAtDuration, targetValue, 0.0001f, "velocity=$initialVelocity")

                val endSpeed = abs(spec.getVelocityFromNanos(durationNanos, initialValue, initialVelocity))
                assertEquals(spec.absVelocityThreshold, endSpeed, 0.05f, "velocity=$initialVelocity")

                val decayAnimation = DecayAnimation(spec, initialValue, initialVelocity)
                val oneMsBeforeEnd = (durationNanos - 1_000_000L).coerceAtLeast(0L)
                val jumpOnFinish = abs(
                    decayAnimation.getValueFromNanos(durationNanos) -
                        decayAnimation.getValueFromNanos(oneMsBeforeEnd)
                )
                assertTrue(
                    jumpOnFinish <= spec.absVelocityThreshold * 0.002f,
                    "Unexpected final-frame snap of $jumpOnFinish px for velocity=$initialVelocity"
                )
            }
        }
    }

    @Test
    fun decaySpec_scalesSettleDurationAndDpDistanceConsistentlyAcross2xAnd3x() {
        val spec2x = CupertinoScrollDecayAnimationSpec(Density(2f))
        val spec3x = CupertinoScrollDecayAnimationSpec(Density(3f))

        val duration270DpAt2x = spec2x.getDurationNanos(0f, 270f * 2f)
        val duration270DpAt3x = spec3x.getDurationNanos(0f, 270f * 3f)
        assertEquals(duration270DpAt2x.toDouble(), duration270DpAt3x.toDouble(), 1_000_000.0)
        assertEquals(1.646, duration270DpAt3x / 1_000_000_000.0, 0.02)

        val duration450DpAt2x = spec2x.getDurationNanos(0f, 450f * 2f)
        val duration450DpAt3x = spec3x.getDurationNanos(0f, 450f * 3f)
        assertEquals(duration450DpAt2x.toDouble(), duration450DpAt3x.toDouble(), 1_000_000.0)
        assertEquals(1.901, duration450DpAt3x / 1_000_000_000.0, 0.02)

        val distanceDpAt2x = spec2x.getTargetValue(0f, 270f * 2f) / 2f
        val distanceDpAt3x = spec3x.getTargetValue(0f, 270f * 3f) / 3f
        assertEquals(distanceDpAt2x, distanceDpAt3x, 0.01f)
    }

    @Test
    fun lazyColumn_at3xDensity_slowPushDoesNotFling() = runSkikoComposeUiTest(
        size = Size(900f, 1800f),
        density = Density(3f),
    ) {
        val listState = LazyListState()
        setContent {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("list"),
            ) {
                items(100) {
                    Box(Modifier.fillMaxWidth().height(60.dp))
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false

        val slowPushPxPerSec = 210f * 3f
        onNodeWithTag("list").performTouchInput {
            swipeWithVelocity(
                start = Offset(450f, 1400f),
                end = Offset(450f, 800f),
                endVelocity = slowPushPxPerSec,
                durationMillis = 1000L,
            )
        }
        val indexAtRelease = listState.firstVisibleItemIndex
        val offsetAtRelease = listState.firstVisibleItemScrollOffset

        mainClock.autoAdvance = true
        waitForIdle()

        assertEquals(indexAtRelease, listState.firstVisibleItemIndex)
        assertEquals(offsetAtRelease, listState.firstVisibleItemScrollOffset)
    }

    @Test
    fun lazyColumn_at3xDensity_flickSettlesWithoutSwallowingSubsequentTap() = runSkikoComposeUiTest(
        size = Size(900f, 1800f),
        density = Density(3f),
    ) {
        val listState = LazyListState()
        var clickedCount = 0
        setContent {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag("list"),
            ) {
                items(200) {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(60.dp)
                            .clickable { clickedCount++ }
                    )
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false

        val flickPxPerSec = 300f * 3f
        onNodeWithTag("list").performTouchInput {
            swipeWithVelocity(
                start = Offset(450f, 1400f),
                end = Offset(450f, 800f),
                endVelocity = flickPxPerSec,
                durationMillis = 300L,
            )
        }

        mainClock.advanceTimeBy(100L)
        assertTrue(listState.isScrollInProgress, "300 dp/s flick should start a fling")

        mainClock.advanceTimeBy(2000L)
        assertFalse(
            listState.isScrollInProgress,
            "300 dp/s fling at @3x should finish before 2.1s"
        )

        onNodeWithTag("list").performTouchInput {
            click(center)
        }
        mainClock.autoAdvance = true
        waitForIdle()

        assertEquals(1, clickedCount, "Tap after fling settles must trigger item click")
    }

    @Test
    fun scrollableDefaultFlingBehavior_updatesThresholdOnLiveDensityChange() = runSkikoComposeUiTest(
        size = Size(900f, 900f),
        density = Density(2f),
    ) {
        var currentDensity by mutableStateOf(Density(2f))
        var consumedDelta = 0f

        setContent {
            CompositionLocalProvider(LocalDensity provides currentDensity) {
                Box(
                    Modifier.size(with(currentDensity) { 900.toDp() })
                        .testTag("scrollable")
                        .scrollable(
                            state = rememberScrollableState { delta ->
                                consumedDelta += delta
                                delta
                            },
                            orientation = Orientation.Vertical,
                        )
                )
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false

        onNodeWithTag("scrollable").performTouchInput {
            swipeWithVelocity(
                start = Offset(450f, 750f),
                end = Offset(450f, 250f),
                endVelocity = 630f,
                durationMillis = 1000L,
            )
        }
        val deltaAtRelease2x = consumedDelta
        mainClock.advanceTimeBy(2500L)
        val flingDeltaAt2x = abs(consumedDelta - deltaAtRelease2x)
        assertTrue(flingDeltaAt2x > 50f, "Expected 630 px/s to fling at @2x, got $flingDeltaAt2x")

        currentDensity = Density(3f)
        mainClock.advanceTimeByFrame()
        consumedDelta = 0f

        onNodeWithTag("scrollable").performTouchInput {
            swipeWithVelocity(
                start = Offset(450f, 750f),
                end = Offset(450f, 250f),
                endVelocity = 630f,
                durationMillis = 1000L,
            )
        }
        val deltaAtRelease3x = consumedDelta
        mainClock.advanceTimeBy(2500L)
        val flingDeltaAt3x = abs(consumedDelta - deltaAtRelease3x)
        assertEquals(0f, flingDeltaAt3x, 0.01f, "Expected 630 px/s not to fling after switch to @3x")
    }

    @Test
    fun nestedScroll_fullyConsumedFlingDoesNotLeakTerminalVelocityToParent() =
        assertNestedPostFling(hitEdge = false)

    @Test
    fun nestedScroll_hittingEdgePassesRemainingVelocityToParent() =
        assertNestedPostFling(hitEdge = true)

    private fun assertNestedPostFling(hitEdge: Boolean) = runSkikoComposeUiTest(
        size = Size(900f, 1800f),
        density = Density(3f),
    ) {
        var velocityAtParent: Float? = null
        var childDistance = 0f
        var parentDistance = 0f
        var atEdge = false
        val parentObserver = object : NestedScrollConnection {
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                velocityAtParent = available.y
                return Velocity.Zero
            }
        }
        setContent {
            val scrollParent = if (hitEdge) {
                Modifier
            } else {
                Modifier.scrollable(
                    state = rememberScrollableState { delta ->
                        delta.also { parentDistance += it }
                    },
                    orientation = Orientation.Vertical,
                    flingBehavior = DefaultFlingBehavior(exponentialDecay()),
                )
            }
            Box(Modifier.fillMaxSize().then(scrollParent).nestedScroll(parentObserver)) {
                Box(
                    Modifier.fillMaxSize()
                        .testTag("child")
                        .scrollable(
                            state = rememberScrollableState { delta ->
                                if (atEdge) 0f else delta.also { childDistance += it }
                            },
                            orientation = Orientation.Vertical,
                        )
                )
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false

        onNodeWithTag("child").performTouchInput {
            swipeWithVelocity(
                start = Offset(450f, 1400f),
                end = Offset(450f, 800f),
                endVelocity = 900f,
                durationMillis = 300L,
            )
        }
        val childAtRelease = childDistance
        val parentAtRelease = parentDistance
        atEdge = hitEdge
        mainClock.advanceTimeBy(4500L)

        val available = checkNotNull(velocityAtParent)
        if (hitEdge) {
            assertTrue(abs(available) > 750f, "Expected unconsumed edge velocity, got $available")
        } else {
            assertTrue(abs(childDistance - childAtRelease) > 300f, "Child must actually fling")
            assertEquals(0f, available, 0.001f)
            assertEquals(
                parentAtRelease,
                parentDistance,
                0.01f,
                "Fully consumed child fling leaked $available px/s to parent"
            )
        }
    }
}
