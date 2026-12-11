/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.interop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.offsetBy
import androidx.compose.ui.test.utils.up
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIButton
import platform.UIKit.UIColor
import platform.UIKit.UIEvent

internal class InteropInteractionModeTest {
    @Test
    fun testUIButtonTapCooperativeDefault() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = {
                    TouchReactingView(
                        onTouchBegin = { beganCount++ },
                        onTouchEnd = { endedCount++ })
                },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    UIKitInteropInteractionMode.Cooperative(),
                    placedAsOverlay = overlay
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)

        delay(UIKitInteropInteractionMode.Cooperative.DefaultDelayMillis + 50L)

        assertEquals(1, beganCount)
        assertEquals(0, endedCount)

        touch.up()

        assertEquals(1, beganCount)
        assertEquals(1, endedCount)
    }

    @Test
    fun testUIButtonCooperativeTouchUpBeforeDelay() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    interactionMode = UIKitInteropInteractionMode.Cooperative(delayMillis = 200),
                    placedAsOverlay = overlay
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)

        delay(100)

        touch.up()

        assertEquals(1, beganCount)
        assertEquals(1, endedCount)
    }

    @Test
    fun testUIButtonCooperativeTouchUpAfterDelay() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    interactionMode = UIKitInteropInteractionMode.Cooperative(delayMillis = 150),
                    placedAsOverlay = overlay
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)

        delay(100)

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)

        delay(100)

        assertEquals(1, beganCount)
        assertEquals(0, endedCount)

        touch.up()

        assertEquals(1, beganCount)
        assertEquals(1, endedCount)
    }

    @Test
    fun testUIButtonNonInteractive() = runUIKitInstrumentedTest { // overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    interactionMode = null,
                    placedAsOverlay = true
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)

        touch.up()

        assertEquals(0, beganCount)
        assertEquals(0, endedCount)
    }

    @Test
    fun testUIButtonTapNonCooperative() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    UIKitInteropInteractionMode.NonCooperative,
                    placedAsOverlay = overlay
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()
        waitForIdle()

        assertEquals(1, beganCount, "Touch down - beganCount")
        assertEquals(0, endedCount, "Touch down - endedCount")

        touch.up()

        assertEquals(1,beganCount, "Touch up - beganCount")
        assertEquals(1, endedCount, "Touch up - endedCount")
    }

    @Test
    fun testUIButtonLongTapNonCooperative() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    UIKitInteropInteractionMode.NonCooperative,
                    placedAsOverlay = overlay
                )
            )
        }

        val touch = findNodeWithTag("Button")
            .touchDown()

        assertEquals(1, beganCount)
        assertEquals(0, endedCount)

        delay(200)

        touch.up()

        assertEquals(1,beganCount)
        assertEquals(1, endedCount)
    }

    @Test
    fun testCroppedInteropDoesNotReceiveTouchesOutsideClipArea() = runUIKitInstrumentedTest {
        val clipOrigin = DpOffset(x = 50.dp, y = 150.dp)
        val clipSize = 100.dp
        val interopSize = 200.dp
        val outsideMargin = 5.dp
        val clipCenter = clipOrigin.offsetBy(clipSize / 2, clipSize / 2)
        val outsidePoints = listOf(
            DpOffset(x = clipOrigin.x - outsideMargin, y = clipCenter.y),
            DpOffset(x = clipCenter.x, y = clipOrigin.y - outsideMargin),
            DpOffset(x = clipOrigin.x + clipSize + outsideMargin, y = clipCenter.y),
            DpOffset(x = clipCenter.x, y = clipOrigin.y + clipSize + outsideMargin),
        )
        var beganCount = 0
        var endedCount = 0
        val view = TouchReactingView(
            onTouchBegin = { beganCount++ },
            onTouchEnd = { endedCount++ },
        )

        setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .offset(x = clipOrigin.x, y = clipOrigin.y)
                        .size(clipSize)
                        .clip(RectangleShape)
                ) {
                    UIKitView(
                        factory = { view },
                        modifier = Modifier.requiredSize(interopSize),
                        properties = UIKitInteropProperties(
                            interactionMode = UIKitInteropInteractionMode.NonCooperative,
                            placedAsOverlay = true,
                        )
                    )
                }
            }
        }

        waitUntil("Cropped interop view was not attached") { view.window != null }
        waitForIdle()

        outsidePoints.forEach { point ->
            tap(point)
            assertEquals(0, beganCount, "A touch at $point outside the clip area reached the interop view")
            assertEquals(0, endedCount, "A touch at $point outside the clip area reached the interop view")
        }

        tap(clipCenter)
        assertEquals(1, beganCount, "A touch inside the clip area did not reach the interop view")
        assertEquals(1, endedCount, "A touch inside the clip area did not reach the interop view")
    }

    @Test
    fun testUIButtonDoubleTapNonCooperative() = runUIKitInstrumentedTestWithInterop { overlay ->
        var beganCount = 0
        var endedCount = 0

        setContent {
            UIKitView(
                factory = { TouchReactingView(onTouchBegin = { beganCount++ }, onTouchEnd = { endedCount++ }) },
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("Button"),
                properties = UIKitInteropProperties(
                    UIKitInteropInteractionMode.NonCooperative,
                    placedAsOverlay = overlay
                )
            )
        }

        findNodeWithTag("Button")
            .doubleTap()

        assertEquals(2, beganCount)
        assertEquals(2, endedCount)
    }
}

@OptIn(ExperimentalForeignApi::class)
private class TouchReactingView(
    val onTouchBegin: () -> Unit,
    val onTouchEnd: () -> Unit,
): UIButton(frame = CGRectZero.readValue()) {
    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent?) {
        super.touchesBegan(touches, withEvent)
        onTouchBegin()
    }

    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent?) {
        super.touchesEnded(touches, withEvent)
        onTouchEnd()
    }
}