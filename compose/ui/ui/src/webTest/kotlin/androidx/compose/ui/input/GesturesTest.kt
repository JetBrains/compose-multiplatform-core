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

@file:OptIn(ExperimentalWasmJsInterop::class)

package androidx.compose.ui.input

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.OnCanvasTests
import androidx.compose.ui.dom.domEventOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsArray
import kotlin.js.js
import kotlin.js.toJsArray
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest
import org.w3c.dom.pointerevents.PointerEvent as WebPointerEvent
import org.w3c.dom.pointerevents.PointerEventInit

class GesturesTest : OnCanvasTests {

    @Test
    fun pan() = runTest {
        var currentDensity = Density(1f)

        val pans = mutableListOf<Offset>()

        createComposeWindow {
            currentDensity = LocalDensity.current
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, _, _ -> pans.add(pan) }
            })
        }

        dispatchEvents(
            WebPointerEvent("pointerdown", touch(0, 0, 0)),
            // first move to exceed the touch slop
            WebPointerEvent("pointermove", touch(0, 10, 10)),
            WebPointerEvent("pointermove", touch(0, 10, 20)),
            WebPointerEvent("pointermove", touch(0, 20, 20))
        )

        val actualPan = 10f * currentDensity.density
        assertEquals(3, pans.size)
        assertEquals(Offset(actualPan, actualPan), pans[0])
        assertEquals(Offset(0f, actualPan), pans[1])
        assertEquals(Offset(actualPan, 0f), pans[2])
    }

    @Test
    fun zoomGestureTest() = runTest {
        val zooms = mutableListOf<Float>()

        createComposeWindow {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            zooms.add(zoom)
                        }
                    }
            )
        }

        dispatchEvents(
            // Simulate two touch points starting fairly close together
            WebPointerEvent("pointerdown", touch(0, 50, 50)),
            WebPointerEvent("pointerdown", touch(1, 60, 50)),
            // first move to exceed the touch slop
            WebPointerEvent("pointermove", touch(0, 45, 60)),
            WebPointerEvent("pointermove", touch(1, 65, 50)),
            // Zoom in, zoom > 1
            WebPointerEvent("pointermove", touch(0, 40, 50)),
            WebPointerEvent("pointermove", touch(1, 70, 50)),
            WebPointerEvent("pointermove", touch(0, 30, 50)),
            WebPointerEvent("pointermove", touch(1, 80, 50)),
            // and now zoom out, zoom < 1
            WebPointerEvent("pointermove", touch(0, 35, 50)),
            WebPointerEvent("pointermove", touch(1, 75, 50)),
            WebPointerEvent("pointermove", touch(0, 37, 50)),
            WebPointerEvent("pointermove", touch(1, 73, 50)),
        )

        // Verify that at least one zoom value greater than 1.0 was recorded.
        assertEquals(9, zooms.size)
        println(zooms.joinToString(","))
        assertTrue(zooms[2] > 1 && zooms[2] < zooms[4]) // according to the Offset change
        assertTrue(zooms[5] < 1 && zooms[5] < zooms[7]) // according to the Offset change
    }

    @Test
    // test that multiple pointer events are handled
    fun canReceiveTouchEvents() = runApplicationTest {
        var lastPointerEvent: PointerEvent? = null

        createComposeWindow {
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (coroutineContext.isActive) {
                        lastPointerEvent = awaitPointerEvent()
                    }
                }
            })
        }

        assertNull(lastPointerEvent)

        dispatchEvents(
            WebPointerEvent("pointerdown", touch(0, 50, 50)),
            WebPointerEvent("pointermove", touch(0, 60, 60))
        )

        awaitIdle()

        assertNotNull(lastPointerEvent)
        assertEquals(1, lastPointerEvent!!.changes.size)
        assertEquals(PointerEventType.Move, lastPointerEvent!!.type)

        dispatchEvents(
            WebPointerEvent("pointerup", touch(0, 60, 60))
        )
        lastPointerEvent = null

        dispatchEvents(
            WebPointerEvent("pointerdown", touch(1, 10, 10)),
            WebPointerEvent("pointermove", touch(1, 20, 20))
        )

        awaitIdle()

        assertNotNull(lastPointerEvent)
        assertEquals(1, lastPointerEvent!!.changes.size)
        assertEquals(PointerEventType.Move, lastPointerEvent!!.type)
    }

    @Test
    fun threeTouchesWithTouchEnd() = runApplicationTest {
        val pointerEvents = mutableListOf<PointerEvent>()

        createComposeWindow {
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (coroutineContext.isActive) {
                        pointerEvents.add(awaitPointerEvent())
                    }
                }
            })
        }

        assertTrue(pointerEvents.isEmpty())

        dispatchEvents(
            // +1
            WebPointerEvent("pointerdown", touch(1, 10, 10)),
            // +2
            WebPointerEvent("pointerdown", touch(2, 20, 20)),
            // +3
            WebPointerEvent("pointerdown", touch(3, 30, 30)),
            // -3
            WebPointerEvent("pointerup", touch(3, 30, 30)),
            // -2
            WebPointerEvent("pointerup", touch(2, 20, 20)),
            // -1
            WebPointerEvent("pointerup", touch(1, 10, 10))
        )

        awaitIdle()

        val expected = """
            + 1
            + 1; + 2
            + 1; + 2; + 3
            + 1; + 2; - 3
            + 1; - 2
            - 1
        """.trimIndent()

        val actual = pointerEvents.joinToString("\n") { event ->
            event.changes.sortedBy { it.id.value }.joinToString("; ") {
                if (it.pressed) {
                    "+ ${it.id.value}"
                } else {
                    "- ${it.id.value}"
                }
            }
        }
        assertEquals(expected, actual)
    }

    @Test // Regression: https://youtrack.jetbrains.com/issue/CMP-10249
    fun pointerCancelDoesNotTriggerClick() = runApplicationTest {
        var clicksCount = 0

        createComposeWindow {
            Box(modifier = Modifier.fillMaxSize().clickable { clicksCount++ })
        }

        // Normal click should fire
        dispatchEvents(
            WebPointerEvent("pointerdown", touch(0, 50, 50)),
            WebPointerEvent("pointerup", touch(0, 50, 50))
        )
        awaitIdle()
        assertEquals(1, clicksCount)

        // pointercancel should NOT fire click (browser took over the gesture)
        dispatchEvents(
            WebPointerEvent("pointerdown", touch(1, 50, 50)),
            WebPointerEvent("pointercancel", touch(1, 50, 50))
        )
        awaitIdle()
        assertEquals(1, clicksCount) // still 1 — click was cancelled
    }

    @Test
    fun subPixelMovesAreNotQuantizedToWholeCssPixels() = runApplicationTest {
        val moveDeltas = mutableListOf<Offset>()

        createComposeWindow {
            Box(modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (coroutineContext.isActive) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Move) {
                            moveDeltas.add(event.changes[0].positionChange())
                        }
                    }
                }
            })
        }

        dispatchEvents(
            fractionalTouchEvent("pointerdown", 0, 10.0, 10.0),
            fractionalTouchEvent("pointermove", 0, 10.25, 10.0),
            fractionalTouchEvent("pointermove", 0, 10.5, 10.0)
        )

        awaitIdle()

        assertEquals(2, moveDeltas.size, "sub-pixel moves were dropped: $moveDeltas")
        assertTrue(
            moveDeltas.all { it.x > 0f },
            "sub-pixel moves must report a non-zero delta: $moveDeltas"
        )
    }

    @Test
    fun coalescedPointerMovePopulatesHistoricalAndDispatchesOnce() = runApplicationTest {
        var currentDensity = Density(1f)
        val receivedEvents = mutableListOf<PointerEvent>()
        val velocityTracker = VelocityTracker()

        createComposeWindow {
            currentDensity = LocalDensity.current
            Box(modifier = Modifier.fillMaxSize().padding(start = 20.dp, top = 10.dp)) {
                Box(
                    modifier = Modifier.fillMaxSize().recordPointerEvents(receivedEvents) { event ->
                        val change = event.changes.single()
                        velocityTracker.addPointerInputChange(change)
                        if (event.type == PointerEventType.Move) change.consume()
                    }
                )
            }
        }

        val rect = getCanvas().getBoundingClientRect()
        val baseTime = 3_000_000_100.0
        val coalescedSamples = listOf(
            touchPointerEvent("pointermove", 0, rect.left + 32.0, rect.top + 25.0, baseTime + 10.0, cancelable = false),
            touchPointerEvent("pointermove", 0, rect.left + 38.0, rect.top + 30.0, baseTime + 20.0, cancelable = false),
            touchPointerEvent("pointermove", 0, rect.left + 48.0, rect.top + 35.0, baseTime + 30.0, cancelable = false),
        ).toJsArray()
        val coalescedMove = touchPointerEvent(
            "pointermove", 0, rect.left + 48.0, rect.top + 35.0, baseTime + 30.0, coalescedSamples
        )

        dispatchEvents(
            touchPointerEvent("pointerdown", 0, rect.left + 30.0, rect.top + 20.0, baseTime),
            coalescedMove,
            touchPointerEvent("pointerup", 0, rect.left + 48.0, rect.top + 35.0, baseTime + 40.0),
        )
        awaitIdle()

        val moveEvent = receivedEvents.single { it.type == PointerEventType.Move }
        assertEquals(coalescedMove, moveEvent.domEventOrNull)
        assertTrue(coalescedMove.defaultPrevented)

        val change = moveEvent.changes.single()
        val d = currentDensity.density
        val padX = with(currentDensity) { 20.dp.roundToPx().toFloat() }
        val padY = with(currentDensity) { 10.dp.roundToPx().toFloat() }

        assertEquals(3_000_000_130L, change.uptimeMillis)
        assertOffsetEquals(Offset(48f * d - padX, 35f * d - padY), change.position)
        assertEquals(2, change.historical.size)
        assertEquals(3_000_000_110L, change.historical[0].uptimeMillis)
        assertOffsetEquals(Offset(32f * d - padX, 25f * d - padY), change.historical[0].position)
        assertEquals(3_000_000_120L, change.historical[1].uptimeMillis)
        assertOffsetEquals(Offset(38f * d - padX, 30f * d - padY), change.historical[1].position)

        val velocity = velocityTracker.calculateVelocity()
        assertEquals(1200f * d, velocity.x, 5f * d)
        assertEquals(500f * d, velocity.y, 5f * d)
    }

    @Test
    fun coalescedPointerMoveFallbackWhenEmptySingleOrMissing() = runApplicationTest {
        var currentDensity = Density(1f)
        val events = mutableListOf<PointerEvent>()

        createComposeWindow {
            currentDensity = LocalDensity.current
            Box(modifier = Modifier.fillMaxSize().recordPointerEvents(events))
        }

        val rect = getCanvas().getBoundingClientRect()
        val emptyCoalesced = emptyList<WebPointerEvent>().toJsArray()
        val singleSample = listOf(
            touchPointerEvent("pointermove", 0, rect.left + 30.0, rect.top + 25.0, 120.0)
        ).toJsArray()
        val missingMethodEvent = removeGetCoalescedEvents(
            touchPointerEvent("pointermove", 0, rect.left + 40.0, rect.top + 35.0, 130.0)
        )

        dispatchEvents(
            touchPointerEvent("pointerdown", 0, rect.left + 10.0, rect.top + 10.0, 100.0),
            touchPointerEvent("pointermove", 0, rect.left + 20.0, rect.top + 15.0, 110.0, emptyCoalesced),
            touchPointerEvent("pointermove", 0, rect.left + 30.0, rect.top + 25.0, 120.0, singleSample),
            missingMethodEvent,
            touchPointerEvent("pointerup", 0, rect.left + 40.0, rect.top + 35.0, 140.0),
        )
        awaitIdle()

        val d = currentDensity.density
        val moveEvents = events.filter { it.type == PointerEventType.Move }
        assertEquals(3, moveEvents.size)
        assertTrue(moveEvents.all { it.changes.single().historical.isEmpty() })
        assertOffsetEquals(Offset(20f * d, 15f * d), moveEvents[0].changes.single().position)
        assertOffsetEquals(Offset(30f * d, 25f * d), moveEvents[1].changes.single().position)
        assertOffsetEquals(Offset(40f * d, 35f * d), moveEvents[2].changes.single().position)
    }

    @Test
    fun coalescedPointerMoveInMultiTouchOnlyPopulatesMovedPointer() = runApplicationTest {
        var currentDensity = Density(1f)
        val events = mutableListOf<PointerEvent>()

        createComposeWindow {
            currentDensity = LocalDensity.current
            Box(modifier = Modifier.fillMaxSize().recordPointerEvents(events))
        }

        val rect = getCanvas().getBoundingClientRect()
        val coalescedForPointer1 = listOf(
            touchPointerEvent("pointermove", 1, rect.left + 20.0, rect.top + 10.0, 110.0),
            touchPointerEvent("pointermove", 1, rect.left + 30.0, rect.top + 10.0, 120.0),
            touchPointerEvent("pointermove", 1, rect.left + 40.0, rect.top + 10.0, 130.0),
        ).toJsArray()

        dispatchEvents(
            touchPointerEvent("pointerdown", 1, rect.left + 10.0, rect.top + 10.0, 100.0),
            touchPointerEvent("pointerdown", 2, rect.left + 100.0, rect.top + 100.0, 105.0),
            touchPointerEvent("pointermove", 1, rect.left + 40.0, rect.top + 10.0, 130.0, coalescedForPointer1),
            touchPointerEvent("pointermove", 2, rect.left + 110.0, rect.top + 100.0, 140.0),
            touchPointerEvent("pointerup", 2, rect.left + 110.0, rect.top + 100.0, 150.0),
            touchPointerEvent("pointerup", 1, rect.left + 40.0, rect.top + 10.0, 155.0),
        )
        awaitIdle()

        val d = currentDensity.density
        val moveEvents = events.filter { it.type == PointerEventType.Move }
        assertEquals(2, moveEvents.size)

        val firstMoveByPointer = moveEvents[0].changes.associateBy { it.id.value }
        val moved1 = firstMoveByPointer.getValue(1L)
        val stationary2 = firstMoveByPointer.getValue(2L)
        assertOffsetEquals(Offset(40f * d, 10f * d), moved1.position)
        assertEquals(2, moved1.historical.size)
        assertOffsetEquals(Offset(20f * d, 10f * d), moved1.historical[0].position)
        assertOffsetEquals(Offset(30f * d, 10f * d), moved1.historical[1].position)
        assertOffsetEquals(Offset(100f * d, 100f * d), stationary2.position)
        assertTrue(stationary2.historical.isEmpty())

        val secondMoveByPointer = moveEvents[1].changes.associateBy { it.id.value }
        assertOffsetEquals(Offset(40f * d, 10f * d), secondMoveByPointer.getValue(1L).position)
        assertTrue(secondMoveByPointer.getValue(1L).historical.isEmpty())
        assertOffsetEquals(Offset(110f * d, 100f * d), secondMoveByPointer.getValue(2L).position)
        assertTrue(secondMoveByPointer.getValue(2L).historical.isEmpty())
    }

    @Test
    fun resampledMoveKeepsLastPhysicalSample() = runApplicationTest {
        var density = 1f
        val events = mutableListOf<PointerEvent>()
        createComposeWindow {
            density = LocalDensity.current.density
            Box(Modifier.fillMaxSize().recordPointerEvents(events))
        }
        val rect = getCanvas().getBoundingClientRect()
        val samples = listOf(
            touchPointerEvent("pointermove", 1, rect.left + 30.0, rect.top + 20.0, 110.0),
            touchPointerEvent("pointermove", 1, rect.left + 40.0, rect.top + 20.0, 120.0),
            touchPointerEvent("pointermove", 1, rect.left + 50.0, rect.top + 20.0, 130.0),
        ).toJsArray()
        dispatchEvents(
            touchPointerEvent("pointerdown", 1, rect.left + 20.0, rect.top + 20.0, 100.0),
            touchPointerEvent("pointermove", 1, rect.left + 54.0, rect.top + 20.0, 134.0, samples),
            touchPointerEvent("pointerup", 1, rect.left + 54.0, rect.top + 20.0, 150.0),
        )
        awaitIdle()

        val points = events.filter { it.type == PointerEventType.Move }.flatMap { event ->
            val change = event.changes.single()
            change.historical.map { it.uptimeMillis to it.position.x / density } +
                (change.uptimeMillis to change.position.x / density)
        }
        assertTrue(points.any { (t, x) -> t == 130L && abs(x - 50f) < 0.05f }, "Samples: $points")
    }

    @Test
    fun penMovePreservesPressureSamples() = runApplicationTest {
        val events = mutableListOf<PointerEvent>()
        createComposeWindow {
            Box(
                Modifier.fillMaxSize().recordPointerEvents(events) { event ->
                    if (event.type == PointerEventType.Move) event.changes.single().consume()
                }
            )
        }
        val rect = getCanvas().getBoundingClientRect()
        fun pen(
            type: String,
            x: Double,
            time: Double,
            pressure: Double,
            tiltX: Int = 0,
            samples: JsArray<WebPointerEvent>? = null,
        ) = setPen(
            touchPointerEvent(type, 3, rect.left + x, rect.top + 32.0, time, samples),
            pressure,
            tiltX,
        )

        val samples = listOf(
            pen("pointermove", 22.0, 110.0, 0.25, tiltX = 12),
            pen("pointermove", 24.0, 120.0, 0.75, tiltX = 33),
        ).toJsArray()
        val move = pen("pointermove", 24.0, 120.0, 0.75, tiltX = 33, samples = samples)
        dispatchEvents(
            pen("pointerdown", 20.0, 100.0, 0.1),
            move,
            pen("pointerup", 24.0, 140.0, 0.0),
        )
        awaitIdle()

        assertTrue(move.defaultPrevented)
        val moves = events.filter { it.type == PointerEventType.Move }
        val changes = moves.map { it.changes.single() }
        assertEquals(listOf(0.25f, 0.75f), changes.map { it.pressure })
        assertEquals(listOf(12, 33), moves.map { (it.domEventOrNull as WebPointerEvent).tiltX.toInt() })
        assertTrue(events.all { it.changes.single().type == PointerType.Touch })
    }

    private fun Modifier.recordPointerEvents(
        events: MutableList<PointerEvent>,
        onEvent: (PointerEvent) -> Unit = {},
    ): Modifier = pointerInput(Unit) {
        val currentContext = currentCoroutineContext()
        awaitPointerEventScope {
            while (currentContext.isActive) {
                val event = awaitPointerEvent()
                events.add(event)
                onEvent(event)
            }
        }
    }

    private fun assertOffsetEquals(expected: Offset, actual: Offset, tolerance: Float = 0.05f) {
        assertTrue(
            abs(expected.x - actual.x) <= tolerance && abs(expected.y - actual.y) <= tolerance,
            "Expected $expected, actual $actual"
        )
    }

    private fun touch(id: Int, x: Int, y: Int) = PointerEventInit(
        pointerId = id,
        clientX = x,
        clientY = y,
        pointerType = "touch"
    )
}

/**
 * [PointerEventInit] types `clientX`/`clientY` as `Int`, so it cannot express the fractional CSS
 * pixel coordinates a real browser reports. Build the event in JS instead.
 */
// language=js
private fun fractionalTouchEvent(type: String, id: Int, x: Double, y: Double): WebPointerEvent =
    js(
        "new PointerEvent(type, { pointerId: id, clientX: x, clientY: y, " +
            "pointerType: 'touch', isPrimary: true, cancelable: true })"
    )

// language=js
private fun touchPointerEvent(
    type: String,
    id: Int,
    x: Double,
    y: Double,
    timeStamp: Double,
    coalescedEvents: JsArray<WebPointerEvent>? = null,
    cancelable: Boolean = true,
): WebPointerEvent = js(
    """{
        const event = new PointerEvent(type, {
            pointerId: id, clientX: x, clientY: y,
            pointerType: 'touch', isPrimary: true, cancelable: cancelable
        });
        if (coalescedEvents != null) {
            Object.defineProperty(event, 'getCoalescedEvents', { value: () => coalescedEvents, configurable: true });
        }
        Object.defineProperty(event, 'timeStamp', { value: timeStamp, configurable: true });
        return event;
    }"""
)

// language=js
private fun removeGetCoalescedEvents(event: WebPointerEvent): WebPointerEvent = js(
    "{ Object.defineProperty(event, 'getCoalescedEvents', { value: undefined, configurable: true }); return event; }"
)

// language=js
private fun setPen(event: WebPointerEvent, pressure: Double, tiltX: Int): WebPointerEvent = js(
    "{ Object.defineProperty(event, 'pointerType', { value: 'pen' }); Object.defineProperty(event, 'pressure', { value: pressure }); Object.defineProperty(event, 'tiltX', { value: tiltX }); return event; }"
)
