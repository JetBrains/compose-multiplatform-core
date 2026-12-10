/*
 * Copyright 2023 The Android Open Source Project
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

import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.navigationevent.BackGestureRecognizer
import androidx.compose.ui.scene.PointerEventResult
import androidx.compose.ui.uikit.utils.CMPGestureRecognizer
import androidx.compose.ui.uikit.utils.CMPHoverGestureRecognizer
import androidx.compose.ui.uikit.utils.CMPPanGestureRecognizer
import androidx.compose.ui.uikit.utils.CMPPinchGestureRecognizer
import androidx.compose.ui.uikit.utils.CMPScrollView
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.toDpOffset
import androidx.compose.ui.viewinterop.InteropWrappingView
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSStringFromClass
import platform.UIKit.UIEvent
import platform.UIKit.UIEventTypeTouches
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerState
import platform.UIKit.UIGestureRecognizerStateBegan
import platform.UIKit.UIGestureRecognizerStateCancelled
import platform.UIKit.UIGestureRecognizerStateChanged
import platform.UIKit.UIGestureRecognizerStateEnded
import platform.UIKit.UIGestureRecognizerStateFailed
import platform.UIKit.UIGestureRecognizerStatePossible
import platform.UIKit.UIPanGestureRecognizer
import platform.UIKit.UIPinchGestureRecognizer
import platform.UIKit.UIPressesEvent
import platform.UIKit.UIScreenEdgePanGestureRecognizer
import platform.UIKit.UIScrollTypeMaskAll
import platform.UIKit.UIScrollView
import platform.UIKit.UITouch
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.endEditing
import platform.UIKit.setAccessibilityElements
import platform.UIKit.setState
import platform.darwin.NSObject

/**
 * A reason for why touches are sent to Compose
 */
internal enum class TouchesEventKind {
    /**
     * [UIEvent] when `touchesBegan`
     */
    BEGAN,

    /**
     * [UIEvent] when `touchesMoved`
     */
    MOVED,

    /**
     * [UIEvent] when `touchesEnded`
     */
    ENDED
}

private val UIGestureRecognizerState.isOngoing: Boolean
    get() =
        when (this) {
            UIGestureRecognizerStateBegan, UIGestureRecognizerStateChanged -> true
            else -> false
        }

internal typealias TouchesEventHandler = (
    allTrackedTouches: Set<UITouch>,
    changedTouches: Set<UITouch>,
    event: UIEvent?,
    phase: TouchesEventKind
) -> PointerEventResult

/**
 * Implementation of [UIGestureRecognizer] that handles touch events and forwards
 * them. The main difference from the original [UIView] touches based is that it's built on top of
 * [UIGestureRecognizer], which play differently with UIKit touches processing and are required
 * for the correct handling of the touch events in interop scenarios, because they rely on
 * [UIGestureRecognizer] failure requirements and touches interception, which is an exclusive way
 * to control touches delivery to [UIView]s and their [UIGestureRecognizer]s in a fine-grain manner.
 */
private class TouchesGestureRecognizer(
    private var onTouchesEvent: TouchesEventHandler,
    private var onCancelAllTouches: (cancelledTouches: Set<UITouch>) -> Unit,
    private var canIgnoreDragGesture: (UIGestureRecognizer) -> Boolean,
    private var isHigherPriorityGestureTrackingTouches: () -> Boolean
) : CMPGestureRecognizer(target = null, action = null) {
    /**
     * Touches that are currently tracked by the gesture recognizer.
     */
    private val trackedTouches: MutableMap<UITouch, UIView?> = mutableMapOf()

    /**
     * [trackedTouches] whose move callbacks were suppressed while a higher-priority
     * gesture recognizer was still deciding whether to take over the sequence.
     */
    private val trackedTouchesWithSuppressedMoves: MutableSet<UITouch> = mutableSetOf()

    val hasTrackedTouches: Boolean get() = trackedTouches.isNotEmpty()

    /**
     * Scheduled job for the gesture recognizer failure.
     */
    private var failureJob: Job? = null

    init {
        // When recognized, immediately cancel all touches in the subviews.
        // This scenario shouldn't happen due to `delaysTouchesBegan`, so it's
        // more of a defensive line.
        cancelsTouchesInView = true

        // Delays touches reception by underlying views until the gesture recognizer is explicitly
        // stated as failed (aka, the touch sequence is targeted to the interop view).
        delaysTouchesBegan = true
    }

    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent) {
        super.touchesBegan(touches, withEvent)

        // UIKit delays view delivery while its menu passthrough gate handles the touch.
        // Gesture recognizers still receive it, so defer to UIKit before sending a Compose press.
        if (touches.any { touch -> (touch as UITouch).hasWindowPassthroughGate() }) {
            cancelAllTrackedTouches()
            return
        }

        val touchesToHitTestResult = touches.associate { touch ->
            touch as UITouch
            val point = touch.locationInView(view)
            val hitTestResult = view?.hitTest(point, withEvent)?.takeIf { it != view }
            touch to hitTestResult
        }

        fun startTouchesEvent() {
            val isInitialTouches = trackedTouches.isEmpty()
            val startedTouches = touchesToHitTestResult.mapNotNullTo(mutableSetOf()) { it ->
                it.key.takeIf { !trackedTouches.containsKey(it) }
            }
            trackedTouches.putAll(touchesToHitTestResult)
            onTouchesEvent(trackedTouches.keys, startedTouches, withEvent, TouchesEventKind.BEGAN)
            if (isInitialTouches) {
                setState(UIGestureRecognizerStatePossible)
            } else if (state.isOngoing) {
                setState(UIGestureRecognizerStateChanged)
            }
        }

        val interactionMode = touchesToHitTestResult.map {
            it.value?.findAncestorInteractionMode(it.key)
        }.findMostRestrictedInteractionMode()
        when (interactionMode) {
            is UIKitInteropInteractionMode.Cooperative -> {
                startTouchesEvent()
                scheduleTouchesFailureIfNeeded(interactionMode.delayMillis.milliseconds)
            }

            UIKitInteropInteractionMode.NonCooperative -> {
                cancelAllTrackedTouches()
            }

            null -> {
                startTouchesEvent()
            }
        }
    }

    override fun touchesMoved(touches: Set<*>, withEvent: UIEvent) {
        super.touchesMoved(touches, withEvent)

        if (isHigherPriorityGestureTrackingTouches()) {
            markTrackedTouchesAsSuppressedMoves(touches)
            return
        }

        if (touches.any { trackedTouches[it].isNativeTextInputWithDisabledGestures() }) {
            beginGesture()
        }

        fun processGesture() {
            if (trackedTouches.isEmpty()) {
                return
            }
            val result = onTouchesEvent(
                trackedTouches.keys,
                emptySet(),
                withEvent,
                TouchesEventKind.MOVED
            )
            if (result.anyMovementConsumed) {
                beginGesture()
            }
        }

        // The TouchesGestureRecognizer receives touches earlier than its interop scroll views,
        // if any. If an interop scroll view is involved in tracking touches, we let it capture
        // the pan gesture first in order to prioritise the scrolling gesture of the child scroll
        // view.
        val postponeGesture = state == UIGestureRecognizerStatePossible &&
            touches.any { trackedTouches[it].hasTrackingUIScrollView() }
        if (postponeGesture) {
            CoroutineScope(Dispatchers.Main).launch { processGesture() }
        } else {
            processGesture()
        }
    }

    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent) {
        super.touchesEnded(touches, withEvent)

        fun endTouchesEvent() {
            val endedTouches = touches.mapNotNullTo(mutableSetOf()) { it ->
                (it as UITouch).takeIf { trackedTouches.containsKey(it) }
            }

            onTouchesEvent(trackedTouches.keys, endedTouches, withEvent, TouchesEventKind.ENDED)
            stopTrackingTouches(touches)
            if (trackedTouches.isEmpty()) {
                setState(UIGestureRecognizerStateEnded)
            }
        }

        if (isHigherPriorityGestureTrackingTouches()) {
            val touchesWereNotTracked = !touches.containsAnyTrackedTouches()
            val moveTouchesWereSuppressed = touches.containsAnyTrackedTouchesWithSuppressedMoves()

            if (touchesWereNotTracked || moveTouchesWereSuppressed) {
                cancelAllTrackedTouches()
                return
            }
        }

        if (state.isOngoing) {
            endTouchesEvent()
        } else {
            val touchHitTest = touches.firstNotNullOfOrNull { trackedTouches[it] }
            val nativeTextInput = touchHitTest.asNativeTextInput()
            if (touchHitTest != null && nativeTextInput == null) {
                cancelAllTrackedTouches()
            } else {
                if (nativeTextInput?.nativeGesturesEnabled == false) {
                    beginGesture()
                }
                endTouchesEvent()
            }
        }
    }

    override fun touchesCancelled(touches: Set<*>, withEvent: UIEvent) {
        super.touchesCancelled(touches, withEvent)

        cancelAllTrackedTouches()
    }

    private fun beginGesture() {
        if (!state.isOngoing) {
            setState(UIGestureRecognizerStateBegan)
            cancelTouchesFailure()
        }
    }

    private fun cancelAllTrackedTouches() {
        setState(UIGestureRecognizerStateCancelled)
        if (trackedTouches.isNotEmpty()) {
            onCancelAllTouches(trackedTouches.keys)
        }
        trackedTouches.clear()
        trackedTouchesWithSuppressedMoves.clear()
        cancelTouchesFailure()
    }

    private fun Collection<UIKitInteropInteractionMode?>.findMostRestrictedInteractionMode() =
        minBy {
            when (it) {
                UIKitInteropInteractionMode.NonCooperative -> 0
                is UIKitInteropInteractionMode.Cooperative -> it.delayMillis
                null -> Int.MAX_VALUE
            }
        }

    override fun canBePreventedByGestureRecognizer(
        preventingGestureRecognizer: UIGestureRecognizer
    ): Boolean {
        val nativeTextInput = preventingGestureRecognizer.view.asNativeTextInput()
        return if (nativeTextInput != null) {
            nativeTextInput.nativeGesturesEnabled
        } else if (preventingGestureRecognizer is BackGestureRecognizer) {
            cancelAllTrackedTouches()
            true
        } else if (canIgnoreDragGesture(preventingGestureRecognizer)) {
            false
        } else if (preventingGestureRecognizer is ScrollGestureRecognizer
            && preventingGestureRecognizer.state.isOngoing) {
            cancelAllTrackedTouches()
            true
        } else if (isInChildHierarchy(preventingGestureRecognizer.view)) {
            if ((state == UIGestureRecognizerStatePossible || state.isOngoing) &&
                isScrollViewAtTheEndOfScrollableContent(preventingGestureRecognizer)
            ) {
                false
            } else {
                cancelAllTrackedTouches()
                true
            }
        } else {
            if (state.isOngoing || !preventingGestureRecognizer.state.isOngoing) {
                false
            } else {
                cancelAllTrackedTouches()
                true
            }
        }
    }

    override fun canPreventGestureRecognizer(
        preventedGestureRecognizer: UIGestureRecognizer
    ): Boolean {
        val nativeTextInput = preventedGestureRecognizer.view.asNativeTextInput()
        return if (nativeTextInput != null) {
            !nativeTextInput.nativeGesturesEnabled
        } else if (isInChildHierarchy(preventedGestureRecognizer.view)) {
            super.canPreventGestureRecognizer(preventedGestureRecognizer)
        } else if (preventedGestureRecognizer is UIScreenEdgePanGestureRecognizer) {
            preventedGestureRecognizer.isUINavigationControllerContentSwipeGestureRecognizer()
        } else {
            state == UIGestureRecognizerStatePossible || state.isOngoing
        }
    }

    private val activeGestureStates = listOf(
        UIGestureRecognizerStatePossible,
        UIGestureRecognizerStateBegan,
        UIGestureRecognizerStateChanged
    )
    override fun shouldRequireFailureOfGestureRecognizer(
        otherGestureRecognizer: UIGestureRecognizer
    ): Boolean {
        return (otherGestureRecognizer is BackGestureRecognizer &&
            otherGestureRecognizer.state in activeGestureStates) ||
            super.shouldRequireFailureOfGestureRecognizer(otherGestureRecognizer)
    }

    /**
     * Checks if compose can get priority over interop view with UIScrollView on it.
     *
     * @return return true if UIScrollView can no longer scroll content in the direction of the user
     * gesture that UIScrollView detected.
     */
    private fun isScrollViewAtTheEndOfScrollableContent(recognizer: UIGestureRecognizer): Boolean {
        val pan = recognizer as? UIPanGestureRecognizer ?: return false
        val scrollView = recognizer.view as? UIScrollView ?: return false

        val (diffX, diffY) = pan.translationInView(scrollView).useContents { x to y }
        val (offsetX, offsetY) = scrollView.contentOffset.useContents { x to y }
        val (contentWidth, contentHeight) = scrollView.contentSize.useContents { width to height }
        val (scrollWidth, scrollHeight) = scrollView.bounds.useContents { size.width to size.height }
        val insets = scrollView.contentInset.useContents { this }

        // If the scroll view has no scrollable content in a direction, it's always at the "end"
        // in that direction (e.g. OverlayInputView which is a UIScrollView with empty contentSize).
        val canScrollHorizontally = contentWidth > scrollWidth - insets.left - insets.right
        val canScrollVertically = contentHeight > scrollHeight - insets.top - insets.bottom

        val endOfHorizontal = !canScrollHorizontally ||
            (diffX >= 0 && offsetX.equalWithinPixelTolerance(-insets.left)) ||
            (diffX <= 0 && offsetX.equalWithinPixelTolerance(contentWidth - scrollWidth + insets.right))

        val endOfVertical = !canScrollVertically ||
            (diffY >= 0 && offsetY.equalWithinPixelTolerance(-insets.top)) ||
            (diffY <= 0 && offsetY.equalWithinPixelTolerance(contentHeight - scrollHeight + insets.bottom))

        return endOfHorizontal && endOfVertical
    }

    private fun isInChildHierarchy(child: UIView?): Boolean {
        val view = view ?: return false
        var iteratingView = child
        while (iteratingView != null) {
            if (view == iteratingView) {
                return true
            }
            iteratingView = iteratingView.superview
        }
        return false
    }

    /**
     * Intentionally clean up all dependencies to prevent retain cycles that
     * can be caused by implicit capture of the view by UIKit objects (such as [UIEvent]) in
     * some rare scenarios.
     */
    fun dispose() {
        cancelTouchesFailure()
        onTouchesEvent = { _, _, _, _ -> PointerEventResult(anyMovementConsumed = false) }
        onCancelAllTouches = {}
        canIgnoreDragGesture = { false }
        isHigherPriorityGestureTrackingTouches = { false }
        trackedTouches.clear()
        trackedTouchesWithSuppressedMoves.clear()
    }

    /**
     * Schedule the gesture recognizer failure after [delay].
     *
     * We still pass the touches to the interop view
     * until the gesture recognizer is explicitly failed.
     *
     * But when failure happens,
     * all tracked touches are forwarded to runtime as
     * and stop receiving touches from the system.
     *
     * This only happens if the hitTest is not the [OverlayInputView] itself.
     *
     * @see [cancelTouchesFailure]
     */
    private fun scheduleTouchesFailureIfNeeded(delayDuration: Duration?) {
        failureJob?.cancel()

        if (delayDuration != null) {
            failureJob = CoroutineScope(Dispatchers.Main).launch {
                delay(delayDuration)

                cancelAllTrackedTouches()
            }
        }
    }

    private fun cancelTouchesFailure() {
        failureJob?.cancel()
        failureJob = null
    }

    /**
     * Stops tracking the given touches associated with [UIEvent]. If those are the last touches,
     * end the gesture and reset the internal state.
     */
    private fun stopTrackingTouches(touches: Set<*>) {
        for (touch in touches) {
            touch as UITouch
            trackedTouches.remove(touch)
            trackedTouchesWithSuppressedMoves.remove(touch)
        }
    }

    private fun markTrackedTouchesAsSuppressedMoves(touches: Set<*>) {
        for (touch in touches) {
            touch as UITouch
            if (touch in trackedTouches) {
                trackedTouchesWithSuppressedMoves.add(touch)
            }
        }
    }

    private fun Set<*>.containsAnyTrackedTouches(): Boolean {
        for (touch in this) {
            touch as UITouch
            if (touch in trackedTouches) {
                return true
            }
        }
        return false
    }

    private fun Set<*>.containsAnyTrackedTouchesWithSuppressedMoves(): Boolean {
        for (touch in this) {
            touch as UITouch
            if (touch in trackedTouchesWithSuppressedMoves) {
                return true
            }
        }
        return false
    }
}

private class ScrollGestureRecognizer(
    private var onScrollEvent: (position: DpOffset, delta: DpOffset, event: UIEvent?, eventKind: TouchesEventKind) -> Unit,
    private var onCancelScroll: () -> Unit
) : CMPPanGestureRecognizer(target = null, action = null) {

    init {
        setDelaysTouchesBegan(false)
        setDelaysTouchesEnded(false)
        setCancelsTouchesInView(false)
        setAllowedScrollTypesMask(UIScrollTypeMaskAll)
        addTarget(this, NSSelectorFromString(::onPan.name + ":"))
    }

    private var cursorPosition: DpOffset? = null
    private var previousPosition: DpOffset? = null
    private var event: UIEvent? = null

    @OptIn(BetaInteropApi::class)
    @ObjCAction
    fun onPan(gestureRecognizer: UIPanGestureRecognizer) {
        val position = gestureRecognizer.locationInView(view).toDpOffset()

        when (gestureRecognizer.state) {
            UIGestureRecognizerStateBegan -> {
                onScrollEvent(position, DpOffset.Zero, event, TouchesEventKind.BEGAN)
                cursorPosition = position
                previousPosition = position
            }

            UIGestureRecognizerStateChanged -> {
                val delta = (previousPosition ?: position) - position
                onScrollEvent(cursorPosition ?: position, delta, event, TouchesEventKind.MOVED)
                previousPosition = position
            }

            UIGestureRecognizerStateEnded -> {
                val delta = (previousPosition ?: position) - position
                onScrollEvent(cursorPosition ?: position, delta, event, TouchesEventKind.ENDED)
                cursorPosition = null
                previousPosition = null
                event = null
            }

            UIGestureRecognizerStateCancelled, UIGestureRecognizerStateFailed -> {
                onCancelScroll()
                cursorPosition = null
                previousPosition = null
                event = null
            }

            else -> {}
        }
    }

    override fun shouldReceiveEvent(event: UIEvent): Boolean {
        this.event = event
        return super.shouldReceiveEvent(event)
    }

    fun dispose() {
        removeTarget(this, null)
        onScrollEvent = { _, _, _, _  -> }
        onCancelScroll = {}
    }

    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent) {
        // Gesture recognizer only works with the trackpad. All touches should be cancelled.
        setState(UIGestureRecognizerStateFailed)
    }

    override fun touchesMoved(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for scroll gesture
    }

    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for scroll gesture
    }

    override fun touchesCancelled(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for scroll gesture
    }
}

private class PinchGestureRecognizer(
    private var onPinchEvent: (position: DpOffset, scale: Float, event: UIEvent?, eventKind: TouchesEventKind) -> Unit,
    private var onCancelPinch: () -> Unit
) : CMPPinchGestureRecognizer(target = null, action = null) {

    init {
        setDelaysTouchesBegan(false)
        setDelaysTouchesEnded(false)
        setCancelsTouchesInView(false)
        addTarget(this, NSSelectorFromString(::onPinch.name + ":"))
    }

    private var pinchCenter: DpOffset? = null
    private var previousScale: Float = 1f
    private var event: UIEvent? = null

    @OptIn(BetaInteropApi::class)
    @ObjCAction
    fun onPinch(gestureRecognizer: UIPinchGestureRecognizer) {
        val position = gestureRecognizer.locationInView(view).toDpOffset()

        when (gestureRecognizer.state) {
            UIGestureRecognizerStateBegan -> {
                onPinchEvent(position, 1f, event, TouchesEventKind.BEGAN)
                pinchCenter = position
                previousScale = 1f
            }

            UIGestureRecognizerStateChanged -> {
                val scale = gestureRecognizer.scale.toFloat()
                val delta = scale / previousScale
                onPinchEvent(pinchCenter ?: position, delta, event, TouchesEventKind.MOVED)
                previousScale = scale
            }

            UIGestureRecognizerStateEnded -> {
                val scale = gestureRecognizer.scale.toFloat()
                val delta = scale / previousScale
                onPinchEvent(pinchCenter ?: position, delta, event, TouchesEventKind.ENDED)
                pinchCenter = null
                previousScale = 1f
                event = null
            }

            UIGestureRecognizerStateCancelled, UIGestureRecognizerStateFailed -> {
                onCancelPinch()
                pinchCenter = null
                previousScale = 1f
                event = null
            }

            else -> {}
        }
    }

    override fun shouldReceiveEvent(event: UIEvent): Boolean {
        this.event = event
        return super.shouldReceiveEvent(event)
    }

    fun dispose() {
        removeTarget(this, null)
        onPinchEvent = { _, _, _, _ -> }
        onCancelPinch = {}
    }

    override fun touchesBegan(touches: Set<*>, withEvent: UIEvent) {
        // Gesture recognizer only works with the trackpad. All touches should be cancelled.
        setState(UIGestureRecognizerStateFailed)
    }

    override fun touchesMoved(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for pinch gesture
    }

    override fun touchesEnded(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for pinch gesture
    }

    override fun touchesCancelled(touches: Set<*>, withEvent: UIEvent) {
        // Do nothing. No need to handle touches for pinch gesture
    }
}

/**
 * The application can place interop views above and below the rendering canvas which is implemented
 * by using [OverlayInputView] and [BackgroundInputView].
 * The [OverlayInputView] is used to intercept all interaction events except the touches that
 * addressed to the interop views located below the rendering canvas (see [OverlayInputView.hitTest]
 * and  [BackgroundInputView.hitTest] for more details).
 */
internal class OverlayInputView(
    private var hitTestInteropView: (point: CValue<CGPoint>) -> UIView?,
    private var isPointInsideInteractionBounds: (CValue<CGPoint>) -> Boolean,
    private var onTouchesEvent: TouchesEventHandler,
    private var onCancelAllTouches: (cancelledTouches: Set<UITouch>) -> Unit,
    onScrollEvent: (position: DpOffset, delta: DpOffset, event: UIEvent?, eventKind: TouchesEventKind) -> Unit,
    onCancelScroll: () -> Unit,
    onPinchEvent: (position: DpOffset, scale: Float, event: UIEvent?, eventKind: TouchesEventKind) -> Unit,
    onCancelPinch: () -> Unit,
    private var onHoverEvent: (position: DpOffset, event: UIEvent?, eventKind: TouchesEventKind) -> Unit,
    private var onKeyboardPresses: (Set<*>) -> Unit,
    isHigherPriorityGestureTrackingTouches: () -> Boolean,
    private var onRemoveSubview: () -> Unit,
    private var onHasWindowChanged: (Boolean) -> Unit,
) : CMPScrollView(CGRectZero.readValue()) {
    /**
     * Gesture recognizer responsible for processing touches
     * and sending them to the Compose runtime.
     *
     * Also involved in the decision-making process of whether the touch sequence should be
     * passed to the Compose runtime or to the interop view.
     */
    private val touchesGestureRecognizer = TouchesGestureRecognizer(
        onTouchesEvent = ::handleTouchesEvent,
        onCancelAllTouches = ::handleCancelAllTouches,
        canIgnoreDragGesture = { canIgnoreDragGesture(it) },
        isHigherPriorityGestureTrackingTouches = isHigherPriorityGestureTrackingTouches
    )

    private val scrollGestureRecognizer = ScrollGestureRecognizer(
        onScrollEvent = onScrollEvent,
        onCancelScroll = onCancelScroll
    )

    private val customPinchGestureRecognizer = PinchGestureRecognizer(
        onPinchEvent = onPinchEvent,
        onCancelPinch = onCancelPinch
    )

    private val hoverGestureRecognizer =
        CMPHoverGestureRecognizer(this, NSSelectorFromString(::onHover.name + ":")).apply {
            delaysTouchesBegan = false
            delaysTouchesEnded = false
            cancelsTouchesInView = false
        }

    /**
     * See [androidx.compose.ui.draganddrop.IosDragAndDropManager] for more context
     */
    var canIgnoreDragGesture: (UIGestureRecognizer) -> Boolean = { false }

    /**
     * See [androidx.compose.ui.draganddrop.IosDragAndDropManager] for more context
     */
    var setDragDropGesturesEnabled: (isDragDropEnabled: Boolean) -> Unit = {}

    var isInterceptingOutsideEvents: Boolean = false
    var onOutsidePointerEvent: (PointerEventType) -> Unit = {}

    init {
        multipleTouchEnabled = true

        addGestureRecognizer(touchesGestureRecognizer)
        addGestureRecognizer(scrollGestureRecognizer)
        addGestureRecognizer(customPinchGestureRecognizer)
        addGestureRecognizer(hoverGestureRecognizer)

        showsHorizontalScrollIndicator = false
        showsVerticalScrollIndicator = false
        delaysContentTouches = false
        panGestureRecognizer.setEnabled(false)
        panGestureRecognizer.delaysTouchesBegan = false
        panGestureRecognizer.delaysTouchesEnded = false
        bounces = false
        scrollsToTop = false
    }

    override fun willRemoveSubview(subview: UIView) {
        super.willRemoveSubview(subview)

        // `willRemoveSubview` is called during the deinit operation of UIView.
        // Employ safe calls to prevent access to `this` reference that has already been invalidated.
        @Suppress("UNNECESSARY_SAFE_CALL")
        this?.onRemoveSubview?.invoke()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()

        onHasWindowChanged(window != null)
    }

    override fun canBecomeFirstResponder() = true

    override fun canBecomeFocused(): Boolean = false

    override fun pressesBegan(presses: Set<*>, withEvent: UIPressesEvent?) {
        onKeyboardPresses(presses)
        super.pressesBegan(presses, withEvent)
    }

    override fun pressesEnded(presses: Set<*>, withEvent: UIPressesEvent?) {
        onKeyboardPresses(presses)
        super.pressesEnded(presses, withEvent)
    }

    override fun pressesCancelled(presses: Set<*>, withEvent: UIPressesEvent?) {
        onKeyboardPresses(presses)
        super.pressesCancelled(presses, withEvent)
    }

    private val trackedTouchesOutside: MutableSet<UITouch> = mutableSetOf()
    private fun handleTouchesEvent(
        allTrackedTouches: Set<UITouch>,
        changedTouches: Set<UITouch>,
        event: UIEvent?,
        phase: TouchesEventKind
    ): PointerEventResult {
        if (isInterceptingOutsideEvents && event?.type == UIEventTypeTouches) {
            when (phase) {
                TouchesEventKind.BEGAN -> {
                    allTrackedTouches.forEach { touch ->
                        if (!isPointInsideInteractionBounds(touch.locationInView(this))) {
                            val isNewPressEvent = trackedTouchesOutside.isEmpty()
                            trackedTouchesOutside.add(touch)
                            if (isNewPressEvent) {
                                onOutsidePointerEvent(PointerEventType.Press)
                            }
                        }
                    }
                }

                TouchesEventKind.ENDED -> {
                    allTrackedTouches.forEach { touch ->
                        if (touch in trackedTouchesOutside) {
                            trackedTouchesOutside.remove(touch)
                            if (trackedTouchesOutside.isEmpty()) {
                                onOutsidePointerEvent(PointerEventType.Release)
                            }
                        }
                    }
                }

                TouchesEventKind.MOVED -> {}
            }
        }

        return onTouchesEvent(allTrackedTouches, changedTouches, event, phase)
    }

    private fun handleCancelAllTouches(touches: Set<UITouch>) {
        trackedTouchesOutside.clear()
        onCancelAllTouches(touches)
    }

    private var previousSuccessHitTestTimestamp: Double? = null

    override fun hitTest(point: CValue<CGPoint>, withEvent: UIEvent?): UIView? {
        if (!isPointInsideInteractionBounds(point)) {
            if (withEvent?.type != UIEventTypeTouches) {
                return null
            }
            if (isInterceptingOutsideEvents) {
                return this
            }
            if (previousSuccessHitTestTimestamp != withEvent.timestamp) {
                // This workaround needs to send PointerEventType.Press just once
                previousSuccessHitTestTimestamp = withEvent.timestamp
                onOutsidePointerEvent(PointerEventType.Press)
                onOutsidePointerEvent(PointerEventType.Release)
            }
            return null
        }
        if (withEvent?.type != UIEventTypeTouches) {
            return super.hitTest(point, withEvent)
        }
        val interopViewHitTest = hitTestInteropView(point)
        if (interopViewHitTest != null && interopViewHitTest.superview != this) {
            // Interop view is located inside another container.
            return null
        }
        val nativeTextInputViewHitTest = subviews.firstNotNullOfOrNull { it ->
            (it as? NativeTextInputScrollView)?.let {
                val inputPoint = convertPoint(point, toView = it)
                it.hitTest(inputPoint, withEvent)
            }
        }
        setDragDropGesturesEnabled(nativeTextInputViewHitTest == null)
        if (nativeTextInputViewHitTest != null) {
            return nativeTextInputViewHitTest
        }
        return super.hitTest(point, withEvent)
    }

    private var lastHoverPosition: DpOffset? = null

    @OptIn(BetaInteropApi::class)
    @ObjCAction
    fun onHover(gestureRecognizer: CMPHoverGestureRecognizer) {
        val position = gestureRecognizer.locationInView(this).toDpOffset()
        val lastEvent = hoverGestureRecognizer.lastReceivedEvent
        when (gestureRecognizer.state) {
            UIGestureRecognizerStateBegan ->
                onHoverEvent(position, lastEvent, TouchesEventKind.BEGAN)

            UIGestureRecognizerStateChanged ->
                if (lastHoverPosition != position && !touchesGestureRecognizer.hasTrackedTouches) {
                    onHoverEvent(position, lastEvent, TouchesEventKind.MOVED)
                }

            UIGestureRecognizerStateEnded ->
                onHoverEvent(position, lastEvent, TouchesEventKind.ENDED)

            UIGestureRecognizerStateCancelled,
            UIGestureRecognizerStateFailed ->
                onHoverEvent(lastHoverPosition ?: position, lastEvent, TouchesEventKind.ENDED)

            else -> {}
        }
        lastHoverPosition = position
    }

    fun dispose() {
        endEditing(force = true)
        removeGestureRecognizer(touchesGestureRecognizer)
        touchesGestureRecognizer.dispose()
        removeGestureRecognizer(scrollGestureRecognizer)
        scrollGestureRecognizer.dispose()
        removeGestureRecognizer(customPinchGestureRecognizer)
        customPinchGestureRecognizer.dispose()

        removeGestureRecognizer(hoverGestureRecognizer)
        onHoverEvent = { _, _, _ -> }

        hitTestInteropView = { null }
        isPointInsideInteractionBounds = { false }
        setDragDropGesturesEnabled = {}
        canIgnoreDragGesture = { false }
        onKeyboardPresses = {}
        onOutsidePointerEvent = {}
        onTouchesEvent = { _, _, _, _ -> PointerEventResult() }
        onCancelAllTouches = {}
        onRemoveSubview = {}
        onHasWindowChanged = {}
        trackedTouchesOutside.clear()
    }
}

/**
 * The [BackgroundInputView] handles only touch events that occur in the areas of the interop views
 * located below the rendering canvas.
 * All other user input events should be handled by the [OverlayInputView] or with its help.
 */
internal class BackgroundInputView(
    private var onLayoutSubviews: () -> Unit,
    private var hitTestInteropView: (point: CValue<CGPoint>) -> UIView?,
    private var isPointInsideInteractionBounds: (CValue<CGPoint>) -> Boolean,
    onTouchesEvent: TouchesEventHandler,
    onCancelAllTouches: (cancelledTouches: Set<UITouch>) -> Unit,
    isHigherPriorityGestureTrackingTouches: () -> Boolean,
) : UIView(CGRectZero.readValue()) {
    override fun canBecomeFocused(): Boolean = false

    override fun layoutSubviews() {
        super.layoutSubviews()

        onLayoutSubviews()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()

        setNeedsLayout()
    }

    private val touchesGestureRecognizer = TouchesGestureRecognizer(
        onTouchesEvent = onTouchesEvent,
        onCancelAllTouches = onCancelAllTouches,
        canIgnoreDragGesture = { false },
        isHigherPriorityGestureTrackingTouches = isHigherPriorityGestureTrackingTouches
    )

    init {
        multipleTouchEnabled = true

        addGestureRecognizer(touchesGestureRecognizer)

        setAccessibilityElements(emptyList<Any>())
    }

    override fun hitTest(point: CValue<CGPoint>, withEvent: UIEvent?): UIView? {
        if (!isPointInsideInteractionBounds(point)) {
            return null
        }
        return hitTestInteropView(point)
            ?.takeIf { it.superview == this }
            ?.let {
                it.hitTest(
                    point = convertPoint(point, toView = it),
                    withEvent = withEvent
                )
            }
    }

    fun dispose() {
        endEditing(force = true)
        removeGestureRecognizer(touchesGestureRecognizer)
        touchesGestureRecognizer.dispose()

        hitTestInteropView = { null }
        isPointInsideInteractionBounds = { false }
        onLayoutSubviews = {}
    }
}

/**
 * There is no way to associate [InteropWrappingView.interactionMode] with a given [UIView.hitTest]
 * query. This extension method allows finding the nearest [InteropWrappingView] up the view
 * hierarchy and request the value retroactively.
 */
private fun UIView.findAncestorInteractionMode(touch: UITouch): UIKitInteropInteractionMode? {
    var view: UIView? = this
    while (view != null) {
        if (view is InteropWrappingView) {
            return view.interactionMode
        }
        if (view is NativeTextInputScrollView) {
            return view.interactionModeAt(touch.locationInView(view))
        }
        view = view.superview
    }
    return null
}

private fun Double.equalWithinPixelTolerance(other: Double): Boolean {
    return abs(other - this) < 0.1 // Any number smaller than a pixel size is sufficient here
}

private fun UIView?.asNativeTextInput(): NativeTextInputScrollView? = when (this) {
    is NativeTextInputScrollView -> this
    is NativeTextInputView -> superview as? NativeTextInputScrollView
    else -> null
}

private fun UIView?.isNativeTextInputWithDisabledGestures(): Boolean =
    asNativeTextInput()?.nativeGesturesEnabled == false

private fun UIView?.hasTrackingUIScrollView(): Boolean {
    var view: UIView? = this
    while (view != null) {
        if (view is InteropWrappingView) {
            return false
        }
        if (view is UIScrollView &&
            view.userInteractionEnabled &&
            view.scrollEnabled &&
            view.panGestureRecognizer.isEnabled()
        ) {
            if ((view.panGestureRecognizer.state == UIGestureRecognizerStatePossible ||
                    view.panGestureRecognizer.state == UIGestureRecognizerStateBegan) &&
                view.isTracking()
            ) {
                return true
            }
        }
        view = view.superview
    }
    return false
}

/**
 * Detects the private UIKit recognizer that drives iOS 26 full-width `UINavigationController`
 * swipe-back interaction. It is a subclass of `UIScreenEdgePanGestureRecognizer` which can start
 * anywhere across the horizontal axis of the screen.
 *
 * Compose needs to be able to prevent this recognizer after Compose content consumes horizontal
 * movement, for example when a `HorizontalPager` handles the drag. Without that, UIKit can start
 * the navigation pop transition first and cancel Compose's touch stream.
 */
private fun UIGestureRecognizer.isUINavigationControllerContentSwipeGestureRecognizer(): Boolean =
    available(OS.Ios to OSVersion(major = 26)) &&
        this is UIScreenEdgePanGestureRecognizer &&
        className() == "_UIParallaxTransitionPanGestureRecognizer" &&
        name == "UINavigationController.contentSwipe"

private fun UITouch.hasWindowPassthroughGate(): Boolean =
    gestureRecognizers.orEmpty().any { recognizer ->
        recognizer is UIGestureRecognizer && recognizer.view is UIWindow &&
            recognizer.delaysTouchesBegan &&
            recognizer.className() == "_UIPassthroughGateGestureRecognizer"
    }

@OptIn(BetaInteropApi::class)
private fun NSObject.className() = this.`class`()?.let { NSStringFromClass(it) }
