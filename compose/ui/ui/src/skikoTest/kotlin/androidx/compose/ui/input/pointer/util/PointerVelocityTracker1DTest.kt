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

package androidx.compose.ui.input.pointer.util

import kotlin.test.Test
import kotlin.test.assertEquals

class PointerVelocityTracker1DTest {

    private val tolerance = 0.2f

    @Test
    fun calculateVelocity_twoSamples_returnsLinearVelocity() {
        val tracker = PointerVelocityTracker1D(strategy = PointerVelocityTracker1D.Strategy.Lsq2)

        tracker.addDataPoint(0L, 0f)
        tracker.addDataPoint(16L, 16f)

        assertEquals(1000f, tracker.calculateVelocity(), tolerance)

        tracker.resetTracking()
        tracker.addDataPoint(0L, 0f)
        tracker.addDataPoint(16L, -16f)

        assertEquals(-1000f, tracker.calculateVelocity(), tolerance)
    }

    @Test
    fun calculateVelocity_twoSamplesSameTimestamp_returnsZero() {
        val tracker = PointerVelocityTracker1D(strategy = PointerVelocityTracker1D.Strategy.Lsq2)

        tracker.addDataPoint(1000L, 0f)
        tracker.addDataPoint(1000L, 100f)

        assertEquals(0f, tracker.calculateVelocity(Float.MAX_VALUE), tolerance)
    }

    @Test
    fun calculateVelocity_threeSamplesConstantVelocity_returnsLinearVelocity() {
        val tracker = PointerVelocityTracker1D(strategy = PointerVelocityTracker1D.Strategy.Lsq2)

        tracker.addDataPoint(0L, 0f)
        tracker.addDataPoint(16L, 16f)
        tracker.addDataPoint(32L, 32f)

        assertEquals(1000f, tracker.calculateVelocity(), tolerance)
    }

    @Test
    fun calculateVelocity_threeSamplesDecelerating_linearizesWithoutReversingOrOvershooting() {
        // Default preventOppositeVelocity = false matches WebVelocityTracker:
        // raw 3-point Lsq2 would flip to -625 px/s, while swapped 1/3 vs 2/3 weights gave 3125 px/s.
        val tracker = PointerVelocityTracker1D(strategy = PointerVelocityTracker1D.Strategy.Lsq2)

        tracker.addDataPoint(0L, 0f)
        tracker.addDataPoint(16L, 35f)
        tracker.addDataPoint(32L, 40f)

        assertEquals(1250f, tracker.calculateVelocity(), tolerance)
    }

    @Test
    fun calculateVelocity_fourSamplesAccelerating_usesQuadraticLsq2() {
        val tracker = PointerVelocityTracker1D(strategy = PointerVelocityTracker1D.Strategy.Lsq2)

        // Quadratic p(t) = 0.05 * t^2 has derivative 0.1 * t = 3.0 px/ms = 3000 px/s at t = 30 ms.
        tracker.addDataPoint(0L, 0f)
        tracker.addDataPoint(10L, 5f)
        tracker.addDataPoint(20L, 20f)
        tracker.addDataPoint(30L, 45f)

        assertEquals(3000f, tracker.calculateVelocity(), tolerance)
    }
}
