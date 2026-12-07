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

package androidx.compose.ui.scroll

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.up
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue
import platform.UIKit.UITouch

/**
 * Tests that the iOS overscroll effect doesn't swallow the drag delta that nested scroll parents
 * should receive (CMP-9100).
 */
internal class OverscrollNestedScrollTest {

    @Test
    fun testNestedPreScrollReceivesDeltaWhileOverscrolled() = runUIKitInstrumentedTest {
        lateinit var overscrollEffect: OverscrollEffect
        var consumedByParent = 0f
        val connection = object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Let the list start overscrolling first. Ignore the fling after the release.
                if (source != NestedScrollSource.UserInput || !overscrollEffect.isInProgress) {
                    return Offset.Zero
                }
                // Then consume all downward drag delta
                val consumed = available.y.coerceAtLeast(0f)
                consumedByParent += consumed
                return Offset(0f, consumed)
            }
        }

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(LazyListState(), Modifier.nestedScroll(connection), overscrollEffect)
        }

        dragDown().up()
        waitForIdle()

        val expectedMin = with(density) { 100.dp.toPx() }
        assertTrue(
            consumedByParent > expectedMin,
            "Parent should receive the drag delta in onPreScroll while the list is overscrolled, " +
                "but it consumed only $consumedByParent px"
        )
    }

    @Test
    fun testNestedPostScrollReceivesDeltaWhileOverscrolled() = runUIKitInstrumentedTest {
        var postScrollAvailable = 0f
        val connection = object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                // Observe the drag, but don't consume
                if (source == NestedScrollSource.UserInput) {
                    postScrollAvailable += available.y.coerceAtLeast(0f)
                }
                return Offset.Zero
            }
        }
        lateinit var overscrollEffect: OverscrollEffect

        setContent {
            overscrollEffect = rememberOverscrollEffect()!!
            TestList(LazyListState(), Modifier.nestedScroll(connection), overscrollEffect)
        }

        val touch = dragDown()
        val isOverscrollInProgress = overscrollEffect.isInProgress
        touch.up()
        waitForIdle()

        assertTrue(isOverscrollInProgress, "Overscroll should be in progress")
        val expectedMin = with(density) { 100.dp.toPx() }
        assertTrue(
            postScrollAvailable > expectedMin,
            "Parent should receive the unconsumed drag delta in onPostScroll while the list is " +
                "overscrolled, but it received only $postScrollAvailable px"
        )
    }

    /**
     * Drags down from the center of the screen in several steps, each delivered in a separate
     * frame, and returns the touch without lifting it.
     */
    private fun UIKitInstrumentedTest.dragDown(): UITouch {
        val start = screenSize.center
        val touch = touchDown(start)
        val dragDelta = screenSize.center.y / 10
        for (step in 1..10) {
            touch.dragTo(y = start.y + dragDelta * step)
            waitForIdle()
        }
        return touch
    }

    @Composable
    private fun TestList(
        state: LazyListState,
        modifier: Modifier,
        overscrollEffect: OverscrollEffect? = rememberOverscrollEffect()
    ) {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            state = state,
            overscrollEffect = overscrollEffect
        ) {
            items(100) {
                Box(Modifier.fillMaxWidth().height(50.dp))
            }
        }
    }
}
