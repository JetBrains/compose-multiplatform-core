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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.MockOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.runTest
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIAccessibilityLayoutChangedNotification
import platform.UIKit.UIView

@OptIn(ExperimentalForeignApi::class, ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class AccessibilityMediatorTest {

    @Test
    fun inactiveMediatorDoesNotWakeDispatcherOnInvalidation() = runTest {
        val dispatcher = CountingCoroutineDispatcher(StandardTestDispatcher(testScheduler))
        val mediator = createMediator(coroutineContext = dispatcher)
        try {
            testScheduler.runCurrent()
            dispatcher.dispatchCount = 0

            mediator.isEnabled = true
            assertFalse(
                mediator.hasPendingInvalidations,
                "Enabling an inactive mediator must not mark pending invalidations"
            )
            testScheduler.runCurrent()
            assertEquals(
                0,
                dispatcher.dispatchCount,
                "Enabling an inactive mediator must not wake its dispatcher"
            )

            repeat(10) {
                mediator.onLayoutChange(nodeId = 1)
                mediator.onSemanticsChange()
                assertFalse(
                    mediator.hasPendingInvalidations,
                    "Inactive accessibility mediator must not mark pending invalidations"
                )
                testScheduler.runCurrent()
            }

            assertEquals(
                0,
                dispatcher.dispatchCount,
                "Inactive accessibility mediator must not wake its dispatcher on layout/semantics changes"
            )
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun deactivatedMediatorAfterCleanupStopsWakingDispatcher() = runTest {
        val dispatcher = CountingCoroutineDispatcher(StandardTestDispatcher(testScheduler))
        var screenReaderActive = false
        val mediator = createMediator(
            coroutineContext = dispatcher,
            onScreenReaderActive = { screenReaderActive = it }
        )
        try {
            mediator.isEnabled = true
            testScheduler.runCurrent()
            mediator.activateAccessibilityIfNeeded()
            assertTrue(screenReaderActive)

            mediator.onLayoutChange(nodeId = 1)
            testScheduler.runCurrent()

            testScheduler.advanceTimeBy(2.seconds)
            testScheduler.runCurrent()
            assertFalse(
                screenReaderActive,
                "Mediator must clean up and deactivate after 2 s without accessibility reads"
            )

            dispatcher.dispatchCount = 0
            repeat(10) {
                mediator.onLayoutChange(nodeId = 1)
                mediator.onSemanticsChange()
                assertFalse(mediator.hasPendingInvalidations)
                testScheduler.runCurrent()
            }

            assertEquals(
                0,
                dispatcher.dispatchCount,
                "Mediator must stop waking its dispatcher once idle cleanup deactivates accessibility"
            )
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun disabledMediatorClearsRootThenIgnoresFurtherInvalidations() = runTest {
        val dispatcher = CountingCoroutineDispatcher(StandardTestDispatcher(testScheduler))
        var screenReaderActive = false
        val mediator = createMediator(
            coroutineContext = dispatcher,
            onScreenReaderActive = { screenReaderActive = it }
        )
        try {
            mediator.isEnabled = true
            testScheduler.runCurrent()
            mediator.activateAccessibilityIfNeeded()
            assertTrue(screenReaderActive)

            mediator.isEnabled = false
            testScheduler.runCurrent()
            assertFalse(
                screenReaderActive,
                "Disabling an active mediator must still clear the accessibility root"
            )

            dispatcher.dispatchCount = 0
            repeat(10) {
                mediator.onLayoutChange(nodeId = 1)
                mediator.onSemanticsChange()
                assertFalse(
                    mediator.hasPendingInvalidations,
                    "Disabled mediator with cleared root must not mark pending invalidations"
                )
                testScheduler.runCurrent()
            }

            assertEquals(
                0,
                dispatcher.dispatchCount,
                "Disabled mediator with cleared root must not wake its dispatcher"
            )
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun reEnablingActiveMediatorRestoresRootElement() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var screenReaderActive = false
        val mediator = createMediator(
            coroutineContext = dispatcher,
            onScreenReaderActive = { screenReaderActive = it }
        )
        try {
            mediator.isEnabled = true
            testScheduler.runCurrent()
            mediator.activateAccessibilityIfNeeded()
            assertTrue(screenReaderActive)

            mediator.isEnabled = false
            testScheduler.runCurrent()
            assertFalse(screenReaderActive)

            mediator.isEnabled = true
            testScheduler.runCurrent()
            assertTrue(
                screenReaderActive,
                "Re-enabling a still-active mediator must restore the accessibility root"
            )
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun activeMediatorSyncsOnInvalidation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var layoutChangedCount = 0
        val mediator = createMediator(coroutineContext = dispatcher)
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
            assertTrue(mediator.hasPendingInvalidations)

            testScheduler.runCurrent()
            assertEquals(1, layoutChangedCount, "Active mediator must sync on invalidation")
        } finally {
            AccessibilityNotification.onNotificationPostedForTests = null
            mediator.dispose()
        }
    }

    @Test
    fun immediateFirstReadThenIdleReleasesTheTree() = runTest {
        var active = false
        val mediator = createMediator(
            coroutineContext = StandardTestDispatcher(testScheduler),
            onScreenReaderActive = { active = it }
        )
        try {
            testScheduler.runCurrent()
            mediator.isEnabled = true
            mediator.activateAccessibilityIfNeeded()
            assertTrue(active)
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(2.seconds)
            testScheduler.runCurrent()
            assertFalse(active, "A single read during enablement must not keep an idle tree active")
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun followUpReadAfterActivationKeepsStaticTreeActive() = runTest {
        var active = false
        val mediator = createMediator(
            coroutineContext = StandardTestDispatcher(testScheduler),
            onScreenReaderActive = { active = it }
        )
        try {
            testScheduler.runCurrent()
            mediator.isEnabled = true
            mediator.activateAccessibilityIfNeeded()
            assertTrue(active)
            testScheduler.runCurrent()

            mediator.activateAccessibilityIfNeeded()
            testScheduler.advanceTimeBy(2.seconds)
            testScheduler.runCurrent()
            assertTrue(
                active,
                "A follow-up read after initial sync must keep the static tree active"
            )

            mediator.onLayoutChange(nodeId = 1)
            testScheduler.runCurrent()
            testScheduler.advanceTimeBy(2.seconds)
            testScheduler.runCurrent()
            assertFalse(
                active,
                "An unread invalidation sync must still release the tree after 2 s"
            )
        } finally {
            mediator.dispose()
        }
    }

    @Test
    fun focusReceivedAfterFirstReadKeepsTheElementAlive() = runSkikoComposeUiTest {
        setContent {
            Box(Modifier.size(64.dp).testTag("target").semantics { contentDescription = "Target" })
        }
        val node = onNodeWithTag("target").fetchSemanticsNode()
        val scheduler = TestCoroutineScheduler()
        var active = false
        val mediator = AccessibilityMediator(
            view = UIView(frame = CGRectMake(0.0, 0.0, 300.0, 300.0)),
            owner = checkNotNull(node.layoutNode.owner).semanticsOwner,
            coroutineContext = StandardTestDispatcher(scheduler),
            performEscape = { false },
            onScreenReaderActive = { active = it },
        )
        try {
            scheduler.runCurrent()
            mediator.isEnabled = true
            scheduler.runCurrent()
            mediator.activateAccessibilityIfNeeded()
            val key = AccessibilityElementKey.Semantics(node.id)
            val element = checkNotNull(mediator.getAccessibilityElement(key))
            assertTrue(element.isAccessibilityElement())
            scheduler.runCurrent()

            element.accessibilityElementDidBecomeFocused()
            scheduler.advanceTimeBy(2.seconds)
            scheduler.runCurrent()
            assertTrue(active, "Focused tree was deactivated without a focus loss")
            assertTrue(mediator.getAccessibilityElement(key) === element)

            element.accessibilityElementDidLoseFocus()
            mediator.onSemanticsChange()
            scheduler.runCurrent()
            scheduler.advanceTimeBy(2.seconds)
            scheduler.runCurrent()
            assertFalse(active, "Unfocused, unread tree must still be released")
        } finally {
            mediator.dispose()
        }
    }

    private fun createMediator(
        coroutineContext: CoroutineContext,
        onScreenReaderActive: (Boolean) -> Unit = {},
    ): AccessibilityMediator {
        registerSkikoComposeImplementation()
        val owner = MockOwner()
        owner.root.attach(owner)
        val view = UIView(frame = CGRectMake(0.0, 0.0, 100.0, 100.0))
        return AccessibilityMediator(
            view = view,
            owner = owner.semanticsOwner,
            coroutineContext = coroutineContext,
            performEscape = { false },
            onScreenReaderActive = onScreenReaderActive,
        )
    }
}

@OptIn(InternalCoroutinesApi::class)
private class CountingCoroutineDispatcher(
    private val delegate: TestDispatcher,
) : CoroutineDispatcher(), Delay by (delegate as Delay) {
    var dispatchCount = 0

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatchCount++
        delegate.dispatch(context, block)
    }
}
