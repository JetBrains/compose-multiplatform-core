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

package androidx.compose.ui.platform

import androidx.compose.ui.node.MockOwner
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIAccessibilityLayoutChangedNotification
import platform.UIKit.UIView

@OptIn(ExperimentalForeignApi::class)
class AccessibilityMediatorSyncThrottleTest {

    @Test
    fun zeroMotionDurationScalePreservesSyncThrottleDelay() = assertSyncThrottleDelay(
        scaleFactor = 0f,
        throttledBefore = 99.milliseconds,
        remainingDelay = 1.milliseconds,
    )

    @Test
    fun positiveMotionDurationScaleScalesSyncThrottleDelay() = assertSyncThrottleDelay(
        scaleFactor = 0.01f,
        throttledBefore = Duration.ZERO,
        remainingDelay = 1.milliseconds,
    )

    @Test
    fun defaultMotionDurationScaleUses100msThrottleDelay() = assertSyncThrottleDelay(
        scaleFactor = null,
        throttledBefore = 99.milliseconds,
        remainingDelay = 1.milliseconds,
    )

    @Test
    fun infiniteMotionDurationScaleUses100msThrottleDelay() = assertSyncThrottleDelay(
        scaleFactor = Float.POSITIVE_INFINITY,
        throttledBefore = 99.milliseconds,
        remainingDelay = 1.milliseconds,
    )

    @Test
    fun largeMotionDurationScaleIsClampedTo100msThrottleDelay() = assertSyncThrottleDelay(
        scaleFactor = 2f,
        throttledBefore = 99.milliseconds,
        remainingDelay = 1.milliseconds,
    )

    private fun assertSyncThrottleDelay(
        scaleFactor: Float?,
        throttledBefore: Duration,
        remainingDelay: Duration,
    ) = runTest {
        val baseContext: CoroutineContext = StandardTestDispatcher(testScheduler)
        val coroutineContext = if (scaleFactor != null) {
            baseContext + MotionDurationScaleImpl().apply { this.scaleFactor = scaleFactor }
        } else {
            baseContext
        }
        var layoutChangedCount = 0
        val mediator = createMediator(coroutineContext = coroutineContext)
        try {
            AccessibilityNotification.onNotificationPostedForTests = { notification ->
                if (notification.notification == UIAccessibilityLayoutChangedNotification) {
                    layoutChangedCount++
                }
            }
            mediator.isEnabled = true
            testScheduler.runCurrent()
            mediator.activateAccessibilityIfNeeded()

            layoutChangedCount = 0
            mediator.onLayoutChange(nodeId = 1)
            testScheduler.runCurrent()
            assertEquals(1, layoutChangedCount)

            mediator.onLayoutChange(nodeId = 1)
            if (throttledBefore > Duration.ZERO) {
                testScheduler.advanceTimeBy(throttledBefore)
            }
            testScheduler.runCurrent()
            assertEquals(
                1,
                layoutChangedCount,
                "Second sync must remain throttled at $throttledBefore for scaleFactor=$scaleFactor"
            )

            testScheduler.advanceTimeBy(remainingDelay)
            testScheduler.runCurrent()
            assertEquals(
                2,
                layoutChangedCount,
                "Second sync must run at ${throttledBefore + remainingDelay} for scaleFactor=$scaleFactor"
            )
        } finally {
            AccessibilityNotification.onNotificationPostedForTests = null
            mediator.dispose()
        }
    }

    private fun createMediator(coroutineContext: CoroutineContext): AccessibilityMediator {
        registerSkikoComposeImplementation()
        val owner = MockOwner()
        owner.root.attach(owner)
        val view = UIView(frame = CGRectMake(0.0, 0.0, 100.0, 100.0))
        return AccessibilityMediator(
            view = view,
            owner = owner.semanticsOwner,
            coroutineContext = coroutineContext,
            performEscape = { false },
            onScreenReaderActive = {},
        )
    }
}
