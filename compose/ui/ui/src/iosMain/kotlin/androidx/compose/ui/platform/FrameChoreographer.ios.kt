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

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.TestOnly
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.uikit.toNanoSeconds
import androidx.compose.ui.window.DisplayLinkFrameRate
import androidx.compose.ui.window.IosOutOfFrameExecutor
import androidx.compose.ui.window.ReduceMotionStatusListener
import androidx.compose.ui.window.SceneForegroundStateListener
import kotlin.coroutines.CoroutineContext
import kotlin.math.min
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSTimeInterval
import platform.QuartzCore.CADisplayLink
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIScreen
import platform.UIKit.UIWindow
import platform.darwin.NSInteger
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.objc.OBJC_ASSOCIATION_RETAIN
import platform.objc.objc_getAssociatedObject
import platform.objc.objc_setAssociatedObject

/**
 * Manages recomposition, frame adjustment, and rendering synchronization for all Compose containers
 * inside a single `UIWindow`.
 */
internal class FrameChoreographer private constructor(
    window: UIWindow,
    baseCoroutineContext: CoroutineContext = Dispatchers.Main
) {
    companion object {
        fun choreographerForWindow(window: UIWindow): FrameChoreographer {
            return window.frameChoreographer ?: FrameChoreographer(window).also {
                window.frameChoreographer = it
            }
        }

        @TestOnly
        fun configureForWindow(window: UIWindow, coroutineContext: CoroutineContext) {
            window.frameChoreographer?.dispose()
            window.frameChoreographer = FrameChoreographer(window, coroutineContext)
        }

        @TestOnly
        fun updateMotionSpeedForWindow(window: UIWindow) {
            window.frameChoreographer?.updateMotionSpeed()
        }

        @TestOnly
        fun disposeForWindow(window: UIWindow) {
            window.frameChoreographer?.dispose()
            window.frameChoreographer = null
        }

        private const val FramesToAdvanceAfterInvalidation = 2
    }

    /**
     * Interface for receiving callbacks related to frame rendering and out-of-frame processing.
     */
    interface Listener {
        /**
         * Callback method triggered on each frame refresh in synchronization with the display's refresh rate.
         */
        fun onDisplayLinkTick()

        /**
         * The next runloop is performed after all draw calls are processed and before the next
         * runloop starts, so this is the moment out-of-frame work should run.
         */
        fun onOutOfFrame(lastFrameTimestamp: NSTimeInterval, targetTimestamp: NSTimeInterval) = Unit
    }

    /**
     * Tracks ongoing activities that keep the display link running (i.e. producing frames) even
     * when there is nothing to redraw, such as an in-progress animation or gesture.
     */
    interface ActivitiesHandler {
        /**
         * Registers [count] started activities. While at least one activity is ongoing the display
         * link keeps ticking.
         */
        fun onActivitiesStarted(count: Int = 1)

        /**
         * Marks [count] previously started activities as finished, allowing the display link to
         * pause once no activities remain.
         */
        fun onActivitiesEnded(count: Int = 1)

        /**
         * Releases this handler and ends any activities it still holds.
         */
        fun dispose()
    }

    private val motionDurationScale = MotionDurationScaleImpl()

    val coroutineContext: CoroutineContext = baseCoroutineContext + motionDurationScale

    val frameRecomposer = FrameRecomposer(
        coroutineContext = coroutineContext,
        invalidate = ::requestFrame
    )

    private val displayLink = CADisplayLink.displayLinkWithTarget(
        target = DisplayLinkProxy(::onDisplayLinkTick),
        selector = NSSelectorFromString(DisplayLinkProxy::handleDisplayLinkTick.name)
    ).also {
        it.addToRunLoop(NSRunLoop.mainRunLoop, NSRunLoopCommonModes)
    }

    private val displayLinkFrameRate = DisplayLinkFrameRate(displayLink).also {
        val screen = window.windowScene?.screen ?: UIScreen.mainScreen
        val maximumFramesPerSecond = screen.maximumFramesPerSecond
        it.maximumFramesPerSecond = maximumFramesPerSecond
        it.preferredFramesPerSecond = maximumFramesPerSecond
    }

    private val windowRef = WeakReference(window)
    private val foregroundStateListener = SceneForegroundStateListener(
        getScene = { windowRef.get()?.windowScene },
        onSceneForegroundStateChanged = { inForeground -> isSceneInForeground = inForeground }
    )

    private val reduceMotionStatusListener = ReduceMotionStatusListener(
        onReduceMotionStatusChanged = ::updateMotionSpeed
    )

    private var isSceneInForeground: Boolean = foregroundStateListener.isSceneInForeground
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                requestFrame()
            } else {
                displayLink.paused = true
            }
        }

    val outOfFrameExecutor = IosOutOfFrameExecutor()

    init {
        updateMotionSpeed()
    }

    /**
     * The [listeners] list must not be changed when providing notifications. Also, [onDisplayLinkTick]
     * callback must be called first for every listener no matter at what time it is added.
     *
     * To satisfy the aforementioned conditions and reduce extra runtime memory allocations,
     * use extra lists to hold pending adds / removals.
     */
    private val listeners = mutableListOf<Listener>()
    private val pendingListenersToAdd = mutableListOf<Listener>()
    private val pendingListenersToRemove = mutableListOf<Listener>()

    private var isDisposed = false

    @TestOnly
    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        displayLink.invalidate()
        foregroundStateListener.dispose()
        reduceMotionStatusListener.dispose()
        frameRecomposer.close()
        outOfFrameExecutor.dispose()

        listeners.clear()
        pendingListenersToAdd.clear()
        pendingListenersToRemove.clear()
    }

    private fun updateMotionSpeed() {
        motionDurationScale.scaleFactor = if (UIAccessibilityIsReduceMotionEnabled()) {
            // 0f would cause motion to finish in the next frame callback.
            // See [MotionDurationScale.scaleFactor] for more details.
            0f
        } else {
            1f / (windowRef.get()?.layer?.speed?.takeIf { it > 0 } ?: 1f)
        }
    }

    fun addListener(listener: Listener) {
        if (isDisposed) return
        pendingListenersToAdd.add(listener)
        pendingListenersToRemove.remove(listener)
    }

    fun removeListener(listener: Listener) {
        if (isDisposed) return
        pendingListenersToRemove.add(listener)
        pendingListenersToAdd.remove(listener)
    }

    private var isFrameRateUpdateScheduled = false

    fun voteFrameRate(frameRate: Float, frameRateCategory: Float) {
        if (isDisposed) return
        displayLinkFrameRate.voteFrameRate(frameRate, frameRateCategory)
        scheduleFrameRateUpdateIfNeeded()
    }

    private fun scheduleFrameRateUpdateIfNeeded() {
        if (isFrameRateUpdateScheduled || displayLinkFrameRate.frameRateVote.isNaN()) return
        isFrameRateUpdateScheduled = true
        dispatch_async(dispatch_get_main_queue()) {
            isFrameRateUpdateScheduled = false
            if (isDisposed) return@dispatch_async
            displayLinkFrameRate.updateFrameRateIfNeeded()
        }
    }

    private var reentrancyDepth = 0

    private val dispatchedTasks = mutableListOf<() -> Unit>()

    /**
     * Runs [task] non-reentrantly; if a guarded call is already in progress, runs [task] instead
     * once the outermost guarded call finishes.
     *
     * Use it for platform callbacks that may be re-entered by the platform itself while Compose
     * is executing a guarded call.
     */
    fun runNonReentrantOrDispatch(task: () -> Unit) =
        runNonReentrantOrDispatch(task, dispatchedTask = task)

    /**
     * Runs [task] non-reentrantly; if a guarded call is already in progress, runs
     * [dispatchedTask] instead once the outermost guarded call finishes.
     * Pass `null` as [dispatchedTask] to drop the nested call.
     *
     * Use it for platform callbacks that may be re-entered by the platform itself while Compose
     * is executing a guarded call.
     */
    fun runNonReentrantOrDispatch(task: () -> Unit, dispatchedTask: (() -> Unit)?) {
        if (reentrancyDepth == 0) {
            reentrancyDepth++
            try {
                task()
            } finally {
                reentrancyDepth--
            }
            runDispatchedReentrantTasks()
        } else if (dispatchedTask != null) {
            dispatchedTasks.add {
                reentrancyDepth++
                try {
                    dispatchedTask()
                } finally {
                    reentrancyDepth--
                }
                runDispatchedReentrantTasks()
            }
        }
    }

    /**
     * Marks a re-entrancy section unconditionally and runs [task], then runs the tasks
     * dispatched by nested [runNonReentrantOrDispatch] calls.
     *
     * Use it only for platform entry points that are guaranteed to never be called from inside
     * a guarded Compose call - such a call would be a bug, asserted by `reentrancyDepth == 0`.
     */
    fun <T> runWithReentrantGuard(task: () -> T): T {
        var result: T
        assert(reentrancyDepth == 0)
        reentrancyDepth++
        try {
            result = task()
        } finally {
            reentrancyDepth--
        }
        runDispatchedReentrantTasks()
        return result
    }

    private fun runDispatchedReentrantTasks() {
        if (reentrancyDepth == 0 && dispatchedTasks.isNotEmpty()) {
            val calls = dispatchedTasks.toList()
            dispatchedTasks.clear()
            calls.forEach { it() }
        }
    }

    fun performRecomposerFrameIfNeeded() = runNonReentrantOrDispatch(task = {
        frameRecomposer.performFrame(displayLink.targetTimestamp.toNanoSeconds())
    }, dispatchedTask = null)

    @VisibleForTesting
    internal var ongoingActivitiesCount: Int = 0
        private set(value) {
            assert(value >= 0)
            field = value
            requestFrame()
        }

    fun createActivitiesHandler(): ActivitiesHandler {
        return object : ActivitiesHandler {
            var handlerActivitiesCounter = 0
            var disposed = false

            override fun onActivitiesStarted(count: Int) {
                if (disposed) return
                handlerActivitiesCounter += count
                ongoingActivitiesCount += count
            }

            override fun onActivitiesEnded(count: Int) {
                if (disposed) return
                // TODO: CMP-10557 - Remove min and fix gestures counter
                val endCount = min(count, ongoingActivitiesCount)
                ongoingActivitiesCount -= endCount
                handlerActivitiesCounter -= endCount
                assert(handlerActivitiesCounter >= 0)
            }

            override fun dispose() {
                ongoingActivitiesCount -= handlerActivitiesCounter
                handlerActivitiesCounter = 0
                disposed = true
            }
        }
    }

    private var advancedFramesCount = FramesToAdvanceAfterInvalidation
    fun requestFrame() {
        if (isDisposed) return
        advancedFramesCount = FramesToAdvanceAfterInvalidation
        if (isSceneInForeground) {
            displayLink.paused = false
        }
    }

    @VisibleForTesting
    val preferredFramesPerSecond: NSInteger get() = displayLink.preferredFramesPerSecond

    @VisibleForTesting
    val isDisplayLinkPaused: Boolean get() = displayLink.paused

    @VisibleForTesting
    val currentTargetFrameDuration: NSTimeInterval
        get() = displayLink.targetTimestamp - displayLink.timestamp

    private fun onDisplayLinkTick() {
        if (isDisposed) return
        val lastFrameTimestamp = displayLink.timestamp
        val targetTimestamp = displayLink.targetTimestamp

        // Drain out-of-frame work scheduled between frames before producing this frame.
        outOfFrameExecutor.onFrameStart()

        applyPendingListeners()
        dispatch_async(dispatch_get_main_queue()) {
            if (isDisposed) return@dispatch_async
            outOfFrameExecutor.onFrameEnd()

            applyPendingListenersToRemove()
            var index = 0
            while (!isDisposed && index < listeners.size) {
                listeners[index++].onOutOfFrame(lastFrameTimestamp, targetTimestamp)
            }
        }
        var index = 0
        while (!isDisposed && index < listeners.size) {
            listeners[index++].onDisplayLinkTick()
        }
        if (isDisposed) return

        advancedFramesCount--

        displayLinkFrameRate.updateFrameRateIfNeeded()
        performRecomposerFrameIfNeeded()
        if (isDisposed) return
        if (advancedFramesCount <= 0 && ongoingActivitiesCount == 0) {
            advancedFramesCount = 0
            displayLink.paused = true
        }
    }

    private fun applyPendingListeners() {
        if (pendingListenersToAdd.isNotEmpty()) {
            listeners.addAll(pendingListenersToAdd)
            pendingListenersToAdd.clear()
        }
        applyPendingListenersToRemove()
    }

    private fun applyPendingListenersToRemove() {
        if (pendingListenersToRemove.isNotEmpty()) {
            listeners.removeAll(pendingListenersToRemove)
            pendingListenersToRemove.clear()
        }
    }
}

private val frameChoreographerAssociationKey: COpaquePointer = nativeHeap.alloc<IntVar>().ptr

private var UIWindow.frameChoreographer: FrameChoreographer?
    get() = objc_getAssociatedObject(this, frameChoreographerAssociationKey) as? FrameChoreographer
    set(value) {
        objc_setAssociatedObject(this, frameChoreographerAssociationKey, value, OBJC_ASSOCIATION_RETAIN)
    }

private class DisplayLinkProxy(
    private val callback: () -> Unit
) : NSObject() {
    @OptIn(BetaInteropApi::class)
    @ObjCAction
    fun handleDisplayLinkTick() {
        callback()
    }
}
