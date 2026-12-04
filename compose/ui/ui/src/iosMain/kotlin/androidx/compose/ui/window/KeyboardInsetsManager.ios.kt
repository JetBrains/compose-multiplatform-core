/*
 * Copyright 2024 The Android Open Source Project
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

import androidx.compose.ui.platform.FrameChoreographer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.cinterop.CValue
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectGetMaxY
import platform.CoreGraphics.CGRectGetMinY
import platform.CoreGraphics.CGRectIsEmpty
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIScreen
import platform.UIKit.UIView
import platform.UIKit.UIViewAnimationOptionCurveEaseInOut
import platform.UIKit.UIViewAnimationOptions

internal class KeyboardInsetsManager(
    private val view: UIView,
    private val frameChoreographer: FrameChoreographer,
    private val debugOwner: String = "unknown",
    private val onKeyboardOverlapHeightChanged: (Dp) -> Unit,
) : KeyboardVisibilitySubscriber, FrameChoreographer.Listener {
    private var isDisposed: Boolean = false
    private var isStarted = false
    private val keyboardGeometrySource: KeyboardGeometrySource = KeyboardFrameSource(view)
    private val activitiesHandler = frameChoreographer.createActivitiesHandler()
    private val coroutineScope = CoroutineScope(frameChoreographer.coroutineContext)
    private var awaitingKeyboardFrameJob: Job? = null
    private var activeAnimation: KeyboardAnimation? = null
    private var lastLoggedProgress: Double? = null
    private var displayLinkTickCount = 0
    val hasPendingWork get() = activeAnimation != null || awaitingKeyboardFrameJob != null

    internal fun debugPendingState(): String =
        "owner=$debugOwner view=${view.hashCode()} isStarted=$isStarted " +
            "isDisposed=$isDisposed activeAnimation=${activeAnimation != null} " +
            "awaitingKeyboardFrameJob=${awaitingKeyboardFrameJob != null}"

    private fun debugLog(event: String) {
        println(
            "BUGDBG:ios-keyboard-idle-flake owner=$debugOwner view=${view.hashCode()} " +
                "activeAnimation=${activeAnimation != null} " +
                "awaitingKeyboardFrameJob=${awaitingKeyboardFrameJob != null} event=$event"
        )
    }

    private fun frameDescription(frame: CValue<CGRect>): String =
        frame.useContents { "y=${origin.y},h=${size.height}" }

    private val keyboardFrame: CValue<CGRect>
        get() = keyboardGeometrySource.keyboardFrame

    private data class KeyboardAnimation(
        val progressView: UIView,
        val previousKeyboardTop: Double,
        val targetKeyboardTop: Double,
        val viewBounds: CValue<CGRect>,
    )

    fun start() {
        debugLog("start")
        activeInstances.add(this)
        if (isStarted) {
            debugLog("start skipped")
            return
        }
        isStarted = true

        KeyboardVisibilityListener.initialize()
        KeyboardVisibilityListener.addSubscriber(this)
        frameChoreographer.addListener(this)
        debugLog("start completed")

        animateKeyboardOverlap(
            keyboardFrame,
            keyboardFrame,
            0.0,
            UIViewAnimationOptionCurveEaseInOut
        )
    }

    fun stop() {
        debugLog("stop")
        activeInstances.remove(this)
        if (!isStarted) {
            debugLog("stop skipped")
            return
        }
        isStarted = false
        cancelAwaitingKeyboardFrame()
        KeyboardVisibilityListener.removeSubscriber(this)
        frameChoreographer.removeListener(this)
        cancelActiveAnimation()
        debugLog("stop completed")
    }

    fun dispose() {
        debugLog("dispose")
        check(!isDisposed) { "KeyboardInsetsManager is already disposed" }
        isDisposed = true
        stop()
        activitiesHandler.dispose()
        debugLog("dispose completed")
    }

    /**
     * Wait for the first keyboard frame reported after input startup.
     * Without this, test's `waitForIdle` can return before the keyboard frame starts changing.
     * The wait is bounded because hardware keyboards and zero-sized custom input views never
     * report a visible keyboard frame, and the wait would be indefinite.
     */
    fun awaitKeyboardFrameIfNeeded() {
        debugLog("awaitKeyboardFrameIfNeeded keyboardHeight=${keyboardHeight(keyboardFrame)}")
        cancelAwaitingKeyboardFrame()
        if (keyboardHeight(keyboardFrame) == 0.0) {
            debugLog("awaitKeyboardFrameJob start")
            awaitingKeyboardFrameJob = coroutineScope.launch {
                delay(KEYBOARD_FRAME_AWAIT_TIMEOUT_MILLIS)
                if (awaitingKeyboardFrameJob === coroutineContext[Job]) {
                    debugLog("awaitKeyboardFrameJob timeout")
                    awaitingKeyboardFrameJob = null
                }
            }
        } else {
            debugLog("awaitKeyboardFrameIfNeeded skipped")
        }
    }

    fun cancelAwaitingKeyboardFrame() {
        if (awaitingKeyboardFrameJob != null) {
            debugLog("awaitKeyboardFrameJob cancel")
        }
        awaitingKeyboardFrameJob?.cancel()
        awaitingKeyboardFrameJob = null
    }

    override fun onDisplayLinkTick() {
        activeAnimation?.let { animation ->
            val progress = animation.progress()
            displayLinkTickCount++
            val lastProgress = lastLoggedProgress
            if (
                lastProgress == null ||
                abs(progress - lastProgress) >= 0.1 ||
                displayLinkTickCount % 10 == 0
            ) {
                debugLog("displayLinkTick progress=$progress")
                lastLoggedProgress = progress
            }

            onKeyboardOverlapHeightChanged(animation.keyboardOverlapHeight(progress))
            if (progress >= 1.0) {
                debugLog("displayLinkTick finish progress=$progress")
                finishAnimation(animation)
            }
        }
    }

    override fun keyboardWillShow(
        targetFrame: CValue<CGRect>,
        duration: Double,
        animationOptions: UIViewAnimationOptions
    ) {
        debugLog("keyboardWillShow frame=${frameDescription(targetFrame)} duration=$duration")
    }

    override fun keyboardWillChangeFrame(
        currentFrame: CValue<CGRect>,
        targetFrame: CValue<CGRect>,
        duration: Double,
        animationOptions: UIViewAnimationOptions
    ) {
        debugLog(
            "keyboardWillChangeFrame current=${frameDescription(currentFrame)} " +
                "target=${frameDescription(targetFrame)} duration=$duration"
        )
        cancelAwaitingKeyboardFrame()
        animateKeyboardOverlap(
            currentFrame = currentFrame,
            targetFrame = targetFrame,
            duration = duration,
            animationOptions = animationOptions
        )
    }

    override fun keyboardWillHide(
        currentFrame: CValue<CGRect>,
        targetFrame: CValue<CGRect>,
        duration: Double,
        animationOptions: UIViewAnimationOptions
    ) {
        debugLog(
            "keyboardWillHide current=${frameDescription(currentFrame)} " +
                "target=${frameDescription(targetFrame)} duration=$duration"
        )
        cancelAwaitingKeyboardFrame()
        // A preceding willChangeFrame may already have animated to the empty target frame.
        if (!CGRectIsEmpty(currentFrame)) {
            animateKeyboardOverlap(
                currentFrame = currentFrame,
                targetFrame = targetFrame,
                duration = duration,
                animationOptions = animationOptions
            )
        } else {
            debugLog("keyboardWillHide skipped empty current frame")
        }
    }

    private fun animateKeyboardOverlap(
        currentFrame: CValue<CGRect>,
        targetFrame: CValue<CGRect>,
        duration: Double,
        animationOptions: UIViewAnimationOptions
    ) {
        val screen = view.window?.screen ?: return
        val screenHeight = screen.bounds.useContents { size.height }
        val resolvedTargetFrame = if (
            CGRectIsEmpty(targetFrame) ||
            isUndockedKeyboard(targetFrame, screen) ||
            CGRectGetMinY(targetFrame) >= screenHeight
        ) {
            CGRectZero.readValue()
        } else {
            keyboardFrame
        }

        animateKeyboard(
            previousKeyboardTop = keyboardTop(currentFrame, screen),
            targetKeyboardTop = keyboardTop(resolvedTargetFrame, screen),
            duration = duration,
            animationOptions = animationOptions
        )
    }

    /** Recomputes overlap after geometry changes, unless a keyboard animation is running. */
    fun updateOverlapForCurrentGeometry() {
        debugLog("updateOverlapForCurrentGeometry")
        // Recomputing would cancel the running animation and snap to the target overlap.
        if (!isStarted || activeAnimation != null) {
            debugLog("updateOverlapForCurrentGeometry skipped")
            return
        }

        val frame = keyboardFrame
        animateKeyboardOverlap(
            currentFrame = frame,
            targetFrame = frame,
            duration = 0.0,
            animationOptions = UIViewAnimationOptionCurveEaseInOut,
        )
    }

    private fun keyboardTop(frame: CValue<CGRect>, screen: UIScreen): Double {
        // For an empty or undocked frame, animate from the screen's bottom edge
        // rather than y = 0 at the top.
        val keyboardFrame = if (CGRectIsEmpty(frame) || isUndockedKeyboard(frame, screen)) {
            screen.bounds.useContents {
                CGRectMake(origin.x, origin.y + size.height, size.width, 0.0)
            }
        } else {
            frame
        }

        val frameInView =
            view.coordinateSpace.convertRect(
                rect = keyboardFrame,
                fromCoordinateSpace = screen.coordinateSpace,
            )
        return CGRectGetMinY(frameInView)
    }

    private fun keyboardHeight(frame: CValue<CGRect>): Double {
        val screen = view.window?.screen ?: return 0.0
        return if (CGRectIsEmpty(frame) || isUndockedKeyboard(frame, screen)) {
            0.0
        } else {
            max(0.0, screen.bounds.useContents { size.height } - CGRectGetMinY(frame))
        }
    }

    private fun isUndockedKeyboard(frame: CValue<CGRect>, screen: UIScreen): Boolean =
        CGRectGetMaxY(frame) < CGRectGetMaxY(screen.bounds) - KEYBOARD_BOTTOM_EDGE_TOLERANCE

    private fun animateKeyboard(
        previousKeyboardTop: Double,
        targetKeyboardTop: Double,
        duration: Double,
        animationOptions: UIViewAnimationOptions
    ) {
        // A willHide notification can interrupt an animation to the docked keyboard shortcut bar.
        // Continue from the visible animation position instead of its previous target.
        debugLog(
            "animateKeyboard request previous=$previousKeyboardTop target=$targetKeyboardTop " +
                "duration=$duration hadActiveAnimation=${activeAnimation != null}"
        )
        val currentKeyboardTop = activeAnimation?.keyboardTop() ?: previousKeyboardTop
        cancelActiveAnimation()

        val viewBounds = view.bounds
        if (currentKeyboardTop == targetKeyboardTop) {
            debugLog("animateKeyboard skipped target reached")
            val overlap =
                (CGRectGetMaxY(viewBounds) - targetKeyboardTop).coerceIn(
                    0.0,
                    viewBounds.useContents { size.height },
                )
            onKeyboardOverlapHeightChanged(overlap.dp)
            return
        }

        // This view is never visible and is not the keyboard. UIKit animates its frame only so
        // its presentation layer can be sampled as a progress value for the keyboard transition.
        val progressView = UIView()
        view.addSubview(progressView)
        val animation =
            KeyboardAnimation(
                progressView = progressView,
                previousKeyboardTop = currentKeyboardTop,
                targetKeyboardTop = targetKeyboardTop,
                viewBounds = viewBounds,
            )
        activeAnimation = animation
        activitiesHandler.onActivitiesStarted()
        lastLoggedProgress = null
        displayLinkTickCount = 0
        debugLog("animateKeyboard started")

        val animationTargetFrame = CGRectMake(0.0, 0.0, 0.0, ANIMATION_TARGET_SIZE)

        UIView.animateWithDuration(
            duration = duration,
            delay = 0.0,
            options = animationOptions,
            animations = {
                progressView.setFrame(animationTargetFrame)
            },
            completion = { _ ->
                finishAnimation(animation)
            }
        )
    }

    private fun KeyboardAnimation.progress(): Double {
        val layer = progressView.layer.presentationLayer() ?: return 0.0
        return layer.frame.useContents { size.height / ANIMATION_TARGET_SIZE }
    }

    private fun KeyboardAnimation.keyboardOverlapHeight(progress: Double = progress()): Dp {
        val keyboardTop = keyboardTop(progress)
        // Clamp after interpolation so the inset stays zero until the keyboard reaches the view.
        return (CGRectGetMaxY(viewBounds) - keyboardTop)
            .coerceIn(0.0, viewBounds.useContents { size.height })
            .dp
    }

    private fun KeyboardAnimation.keyboardTop(progress: Double = progress()): Double =
        previousKeyboardTop + (targetKeyboardTop - previousKeyboardTop) * progress

    private fun finishAnimation(animation: KeyboardAnimation) {
        debugLog("animation finish activeMatch=${activeAnimation === animation}")
        if (activeAnimation !== animation) {
            animation.progressView.removeFromSuperview()
            debugLog("animation finish stale")
            return
        }

        val finalOverlapHeight = animation.keyboardOverlapHeight(progress = 1.0)
        onKeyboardOverlapHeightChanged(finalOverlapHeight)
        activeAnimation = null
        activitiesHandler.onActivitiesEnded()
        animation.progressView.removeFromSuperview()
        debugLog("animation completed")
    }

    private fun cancelActiveAnimation() {
        val animation = activeAnimation ?: return
        debugLog("animation cancel")
        activeAnimation = null
        activitiesHandler.onActivitiesEnded()
        UIView.performWithoutAnimation {
            animation.progressView.layer.removeAllAnimations()
            animation.progressView.removeFromSuperview()
        }
        debugLog("animation canceled")
    }

    internal companion object {
        const val ANIMATION_TARGET_SIZE = 1000.0
        const val KEYBOARD_BOTTOM_EDGE_TOLERANCE = 0.5
        val KEYBOARD_FRAME_AWAIT_TIMEOUT_MILLIS = 500.milliseconds

        private val activeInstances = mutableSetOf<KeyboardInsetsManager>()

        internal fun debugActiveInstances(): List<String> =
            activeInstances.map { it.debugPendingState() }
    }
}
