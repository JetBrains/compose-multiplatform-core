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

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTrackpadInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CupertinoOverscrollEffectTest {

    private val listTag = "list"
    private val firstItemTag = "firstItem"

    @Test
    fun nestedPreScrollReceivesDeltaWhileOverscrolled() = runComposeUiTest {
        // Start slightly scrolled, so that the list reaches the top in the middle of the drag
        // and the remainder of that frame's delta starts the overscroll.
        val listState = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 10)
        var consumedByParent = 0f
        val connection = object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0) {
                    return Offset.Zero
                }
                // Consume all downward drag delta once the list is at the top
                val consumed = available.y.coerceAtLeast(0f)
                consumedByParent += consumed
                return Offset(0f, consumed)
            }
        }

        setContent {
            TestList(listState, Modifier.nestedScroll(connection))
        }

        dragDown(steps = 10, stepPx = 20f)

        assertTrue(
            consumedByParent > 100f,
            "Parent should receive the drag delta in onPreScroll after the list reaches the top, " +
                "but it consumed only $consumedByParent px"
        )
    }

    @Test
    fun nestedPostScrollReceivesDeltaWhileOverscrolled() = runComposeUiTest {
        var postScrollAvailable = 0f
        val connection = object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // Observe, but don't consume
                postScrollAvailable += available.y.coerceAtLeast(0f)
                return Offset.Zero
            }
        }
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(LazyListState(), Modifier.nestedScroll(connection), overscrollEffect)
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        dragDown(steps = 10, stepPx = 20f, release = false)

        assertTrue(overscrollEffect.isInProgress, "Overscroll should be in progress")
        assertTrue(
            postScrollAvailable > 100f,
            "Parent should receive the unconsumed drag delta in onPostScroll while the list is " +
                "overscrolled, but it received only $postScrollAvailable px"
        )

        onNodeWithTag(listTag).performTouchInput { up() }
    }

    @Test
    fun overscrollDoesNotSnapToZeroOnReleaseBeforeFirstSpringFrame() = runComposeUiTest {
        var headerHeightDp by mutableFloatStateOf(20f)
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(
                overscrollEffect = overscrollEffect,
                headerHeight = headerHeightDp.dp
            )
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        dragDown(steps = 10, stepPx = 20f, release = false)
        headerHeightDp = 21f
        waitForIdle()
        headerHeightDp = 22f
        waitForIdle()
        val overscrollDistance = currentOverscrollPx()
        assertTrue(overscrollDistance > 40f)

        mainClock.autoAdvance = false
        onNodeWithTag(listTag).performTouchInput { up() }
        waitForIdle()

        val postReleaseFrame1Px = currentOverscrollPx()
        assertEquals(
            overscrollDistance,
            postReleaseFrame1Px,
            0.5f,
            "Post-release frame 1 overscroll snapped from $overscrollDistance to $postReleaseFrame1Px"
        )
        assertTrue(overscrollEffect.isInProgress)

        mainClock.autoAdvance = true
        waitForIdle()
        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    @Test
    fun overscrollDoesNotSnapToZeroDuringSuspendingPreFlingRedraw() =
        runSuspendingPreFlingOverscrollTest(consumeVelocityInPreFling = true) { overscrollBeforeResume ->
            mainClock.advanceTimeBy(128L)
            val midSpringOverscroll = currentOverscrollPx()
            assertTrue(midSpringOverscroll > 1f && midSpringOverscroll < overscrollBeforeResume)
        }

    @Test
    fun overscrollDoesNotSnapAndRebounceWhenSuspendingPreFlingLeavesVelocityUnconsumed() =
        runSuspendingPreFlingOverscrollTest(consumeVelocityInPreFling = false) { _ ->
            repeat(6) {
                mainClock.advanceTimeByFrame()
                assertTrue(currentOverscrollPx() > 1f)
            }
        }

    @Test
    fun overlappingDragAndFlingCancelsSuspendedPreFlingWithoutSnapping() = runComposeUiTest {
        val firstPreFlingGate = CompletableDeferred<Unit>()
        var preFlingCalls = 0
        var firstPreFlingCancelled = false
        val connection = object : NestedScrollConnection {
            override suspend fun onPreFling(available: Velocity): Velocity {
                preFlingCalls++
                if (preFlingCalls == 1) {
                    try {
                        firstPreFlingGate.await()
                    } finally {
                        if (!firstPreFlingGate.isCompleted) {
                            firstPreFlingCancelled = true
                        }
                    }
                }
                return available
            }
        }
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(
                modifier = Modifier.nestedScroll(connection),
                overscrollEffect = overscrollEffect
            )
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        val list = onNodeWithTag(listTag)
        dragDown(steps = 6, stepPx = 25f, release = false)
        mainClock.autoAdvance = false
        list.performTouchInput {
            moveBy(Offset(0f, 30f), delayMillis = 8L)
            up()
        }
        mainClock.advanceTimeByFrame()
        assertEquals(1, preFlingCalls)

        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, 40f), delayMillis = 8L)
            up()
        }
        waitForIdle()
        assertTrue(firstPreFlingCancelled)
        assertTrue(currentOverscrollPx() > 40f)

        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(2, preFlingCalls)
        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    @Test
    fun overscrollResetsWhenNoFlingIsDispatched() = runComposeUiTest {
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(overscrollEffect = overscrollEffect)
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        overscrollEffect.applyToScroll(Offset(0f, 150f), NestedScrollSource.UserInput) {
            Offset.Zero
        }
        assertTrue(overscrollEffect.isInProgress)

        waitForIdle()

        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    @Test
    fun overscrollSurvivesPauseBeforeTrackpadPanEnd() = runComposeUiTest {
        val state = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 10)
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(state = state, overscrollEffect = overscrollEffect)
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        val list = onNodeWithTag(listTag)
        list.performTrackpadInput {
            moveTo(center)
            panStart()
            panMoveBy(Offset(0f, -160f))
        }
        waitForIdle()
        assertTrue(state.isScrollInProgress)
        assertEquals(0, state.firstVisibleItemScrollOffset)
        val beforeEnd = currentOverscrollPx()
        assertTrue(beforeEnd > 1f, "Overscroll before PanEnd was $beforeEnd px")

        list.performTrackpadInput { panEnd() }
        waitForIdle()

        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    @Test
    fun latePostFlingDoesNotInterruptNextSpring() = runComposeUiTest {
        val resumeFirst = CompletableDeferred<Unit>()
        var postFlingCalls = 0
        var firstReturned = false
        val connection = object : NestedScrollConnection {
            override suspend fun onPreFling(available: Velocity) = available

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                postFlingCalls++
                if (postFlingCalls == 1) {
                    withContext(NonCancellable) { resumeFirst.await() }
                    firstReturned = true
                }
                return available
            }
        }
        setContent { TestList(modifier = Modifier.nestedScroll(connection)) }

        val list = onNodeWithTag(listTag)
        dragDown(steps = 6, stepPx = 25f, release = false)
        mainClock.autoAdvance = false
        list.performTouchInput {
            moveBy(Offset(0f, 30f), delayMillis = 8L)
            up()
        }
        mainClock.advanceTimeByFrame()
        assertEquals(1, postFlingCalls)

        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, 40f), delayMillis = 8L)
            up()
        }
        mainClock.advanceTimeBy(64L)
        assertEquals(2, postFlingCalls)
        val before = currentOverscrollPx()
        assertTrue(before > 10f)

        resumeFirst.complete(Unit)
        mainClock.advanceTimeBy(48L)
        assertTrue(firstReturned)
        val after = currentOverscrollPx()
        assertTrue(after > 1f && after < before, "Overscroll changed from $before to $after px")

        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    @Test
    fun cancelledInFlightFlingResetsOverscroll() = runComposeUiTest {
        lateinit var overscrollEffect: OverscrollEffect
        lateinit var scope: CoroutineScope

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            scope = rememberCoroutineScope()
            TestList(overscrollEffect = overscrollEffect)
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        val enteredFling = CompletableDeferred<Unit>()
        overscrollEffect.applyToScroll(
            delta = Offset(0f, 200f),
            source = NestedScrollSource.UserInput
        ) { Offset.Zero }
        val flingJob = scope.launch {
            overscrollEffect.applyToFling(Velocity(0f, 1000f)) {
                enteredFling.complete(Unit)
                awaitCancellation()
            }
        }
        waitUntil { enteredFling.isCompleted }
        waitForIdle()
        assertTrue(overscrollEffect.isInProgress)

        flingJob.cancel()
        mainClock.advanceTimeByFrame()
        waitForIdle()

        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    private fun runSuspendingPreFlingOverscrollTest(
        consumeVelocityInPreFling: Boolean,
        verifyAfterResume: ComposeUiTest.(overscrollDuringPreFling: Float) -> Unit
    ) = runComposeUiTest {
        val preFlingGate = CompletableDeferred<Unit>()
        var enteredPreFling = false
        var headerHeightDp by mutableFloatStateOf(20f)
        val connection = object : NestedScrollConnection {
            override suspend fun onPreFling(available: Velocity): Velocity {
                enteredPreFling = true
                preFlingGate.await()
                return if (consumeVelocityInPreFling) available else Velocity.Zero
            }
        }
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(
                modifier = Modifier.nestedScroll(connection),
                overscrollEffect = overscrollEffect,
                headerHeight = headerHeightDp.dp
            )
        }
        assertIs<CupertinoOverscrollEffect>(overscrollEffect)

        val list = onNodeWithTag(listTag)
        list.performTouchInput { down(center) }
        repeat(8) {
            list.performTouchInput { moveBy(Offset(0f, 25f), delayMillis = 8L) }
            waitForIdle()
        }

        mainClock.autoAdvance = false
        list.performTouchInput {
            moveBy(Offset(0f, 40f), delayMillis = 8L)
            up()
        }
        mainClock.advanceTimeByFrame()
        assertTrue(enteredPreFling)

        headerHeightDp = 22f
        mainClock.advanceTimeByFrame()
        headerHeightDp = 24f
        mainClock.advanceTimeByFrame()

        val overscrollDuringPreFling = currentOverscrollPx()
        assertTrue(overscrollEffect.isInProgress)
        assertTrue(overscrollDuringPreFling > 40f)

        preFlingGate.complete(Unit)
        verifyAfterResume(overscrollDuringPreFling)

        mainClock.autoAdvance = true
        waitForIdle()
        assertFalse(overscrollEffect.isInProgress)
        assertEquals(0f, currentOverscrollPx(), 0.5f)
    }

    private fun ComposeUiTest.currentOverscrollPx(): Float =
        onNodeWithTag(firstItemTag).fetchSemanticsNode().boundsInRoot.top -
            onNodeWithTag(listTag).fetchSemanticsNode().boundsInRoot.top

    private fun ComposeUiTest.dragDown(
        steps: Int,
        stepPx: Float,
        release: Boolean = true
    ) {
        val list = onNodeWithTag(listTag)
        list.performTouchInput { down(center) }
        // Deliver each move in a separate frame, so that the deltas are not coalesced
        repeat(steps) {
            list.performTouchInput { moveBy(Offset(0f, stepPx)) }
            waitForIdle()
        }
        if (release) {
            list.performTouchInput { up() }
        }
    }

    @Composable
    private fun TestList(
        state: LazyListState = rememberLazyListState(),
        modifier: Modifier = Modifier,
        overscrollEffect: OverscrollEffect? = rememberOverscrollEffect(),
        headerHeight: Dp = 0.dp
    ) {
        Column(modifier.size(200.dp)) {
            if (headerHeight > 0.dp) {
                Box(Modifier.fillMaxWidth().height(headerHeight))
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag(listTag),
                state = state,
                overscrollEffect = overscrollEffect,
            ) {
                items(100) { index ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .then(if (index == 0) Modifier.testTag(firstItemTag) else Modifier)
                    )
                }
            }
        }
    }
}
