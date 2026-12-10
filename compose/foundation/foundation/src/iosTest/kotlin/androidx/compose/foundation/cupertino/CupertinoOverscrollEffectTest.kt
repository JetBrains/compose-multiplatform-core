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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CupertinoOverscrollEffectTest {

    private val listTag = "list"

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
        state: LazyListState,
        modifier: Modifier,
        overscrollEffect: OverscrollEffect? = rememberOverscrollEffect()
    ) {
        LazyColumn(
            modifier = modifier.size(200.dp).testTag(listTag),
            state = state,
            overscrollEffect = overscrollEffect
        ) {
            items(100) {
                Box(Modifier.fillMaxWidth().height(50.dp))
            }
        }
    }
}
