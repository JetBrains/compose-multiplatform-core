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

package androidx.compose.ui.window

import androidx.compose.ui.node.WeakReference
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.objcPtr
import org.jetbrains.skia.gpu.GpuContext
import org.jetbrains.skia.gpu.makeMetalContext
import org.jetbrains.skiko.ExperimentalSkikoApi
import platform.Foundation.NSCondition
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSThread
import platform.Foundation.NSTimer
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Metal.MTLCommandQueueProtocol
import platform.Metal.MTLDeviceProtocol
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UISceneWillEnterForegroundNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Returns `true` when the iOS process is currently in the background (main-thread only).
 */
internal fun isApplicationInBackground(): Boolean =
    UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateBackground

/**
 * Defers closing dirty Skia [GpuContext] instances (and releasing their shared [MTLCommandQueueProtocol])
 * until the process returns to foreground.
 *
 * Skia's `~GrDirectContext()` flushes any unsubmitted `GrOpsTask`s to Metal, which triggers
 * `gpus_ReturnNotPermittedKillClient` (`SIGKILL`) on real iOS hardware if invoked in background.
 */
@OptIn(ExperimentalSkikoApi::class)
internal object PendingForegroundContextDisposal {
    private class ForegroundObserver(
        private val onWillEnterForeground: () -> Unit,
    ) : NSObject() {
        @OptIn(BetaInteropApi::class)
        @ObjCAction
        fun handleWillEnterForeground() {
            onWillEnterForeground()
        }
    }

    private val entries = mutableListOf<Pair<GpuContext, MTLCommandQueueProtocol>>()
    private var observer: ForegroundObserver? = null

    fun enqueue(context: GpuContext, queue: MTLCommandQueueProtocol) {
        check(NSThread.isMainThread) {
            "PendingForegroundContextDisposal.enqueue() must be called on main thread"
        }
        entries.add(context to queue)
        if (observer == null) {
            val newObserver = ForegroundObserver(::flush)
            observer = newObserver
            val selector = NSSelectorFromString(ForegroundObserver::handleWillEnterForeground.name)
            val center = NSNotificationCenter.defaultCenter
            center.addObserver(
                observer = newObserver,
                selector = selector,
                name = UIApplicationWillEnterForegroundNotification,
                `object` = null,
            )
            center.addObserver(
                observer = newObserver,
                selector = selector,
                name = UISceneWillEnterForegroundNotification,
                `object` = null,
            )
        }
    }

    private fun flush() {
        val currentObserver = observer
        if (currentObserver != null) {
            observer = null
            val center = NSNotificationCenter.defaultCenter
            center.removeObserver(
                observer = currentObserver,
                name = UIApplicationWillEnterForegroundNotification,
                `object` = null,
            )
            center.removeObserver(
                observer = currentObserver,
                name = UISceneWillEnterForegroundNotification,
                `object` = null,
            )
        }
        if (entries.isEmpty()) return
        val pending = entries.toList()
        entries.clear()
        pending.forEach { (context, queue) ->
            context.close()
            CachedMetalCommandQueue.release(queue)
        }
    }
}

/**
 * Owns lazy Skia [GpuContext] creation, atomic visibility for [hasGpuContext], and background-safe
 * immediate or deferred teardown tied to the redrawer's inflight command buffers.
 */
@OptIn(ExperimentalSkikoApi::class)
internal class HybridMetalContextLifecycle(
    private val device: MTLDeviceProtocol,
    private val queue: MTLCommandQueueProtocol,
) {
    private var context: GpuContext? = null
    private val hasGpuContextFlag = atomic(false)
    private var pendingDeferredDisposeContext: GpuContext? = null
    private var pendingDeferredDisposeQueue: MTLCommandQueueProtocol? = null

    val hasGpuContext: Boolean
        get() = hasGpuContextFlag.value

    fun getOrCreate(): GpuContext =
        context ?: makeMetalContext(device.objcPtr(), queue.objcPtr()).also {
            context = it
            hasGpuContextFlag.value = true
        }

    fun closeNow() {
        val ctx = context ?: return
        context = null
        hasGpuContextFlag.value = false
        ctx.close()
    }

    /**
     * Detaches the active [GpuContext] for teardown and either releases it immediately, defers
     * closing to [PendingForegroundContextDisposal] when backgrounded with unflushed ops, or
     * stashes it until the last inflight command buffer finishes on GPU.
     */
    fun disposeOrDefer(
        stateCondition: NSCondition,
        waitForInflight: () -> Unit,
        hasInflightLocked: () -> Boolean,
        isInBackgroundLocked: () -> Boolean,
        needsContextResetLocked: () -> Boolean,
        clearNeedsContextResetLocked: () -> Unit,
    ) {
        val deferredContext = context
        context = null
        hasGpuContextFlag.value = false
        waitForInflight()

        // Defer GpuContext/queue release until the last inflight command buffer completes on GPU,
        // and never invoke ~GrDirectContext() in background while unflushed ops may exist.
        val appInBackground = isApplicationInBackground()
        var releaseNow = false
        var deferUntilForeground = false
        stateCondition.doLocked {
            if (!hasInflightLocked()) {
                if ((isInBackgroundLocked() || appInBackground) &&
                    needsContextResetLocked() &&
                    deferredContext != null
                ) {
                    deferUntilForeground = true
                } else {
                    releaseNow = true
                }
                clearNeedsContextResetLocked()
            } else {
                pendingDeferredDisposeContext = deferredContext
                pendingDeferredDisposeQueue = queue
            }
        }
        when {
            releaseNow -> {
                deferredContext?.close()
                CachedMetalCommandQueue.release(queue)
            }
            deferUntilForeground -> {
                PendingForegroundContextDisposal.enqueue(deferredContext!!, queue)
            }
        }
    }

    /**
     * Claims any deferred disposal payload once the last inflight command buffer finishes after
     * `dispose()` (must be called under `stateCondition`). Returns a callback to invoke outside
     * `stateCondition`, or `null` if nothing was deferred.
     */
    fun takeDeferredCleanupLocked(shouldGuardBackgroundClose: Boolean): (() -> Unit)? {
        val ctx = pendingDeferredDisposeContext
        pendingDeferredDisposeContext = null
        val q = pendingDeferredDisposeQueue
        pendingDeferredDisposeQueue = null
        if (ctx == null && q == null) return null
        return {
            dispatch_async(dispatch_get_main_queue()) {
                if (shouldGuardBackgroundClose && ctx != null && q != null && isApplicationInBackground()) {
                    PendingForegroundContextDisposal.enqueue(ctx, q)
                } else {
                    ctx?.close()
                    if (q != null) CachedMetalCommandQueue.release(q)
                }
            }
        }
    }
}

/**
 * Coordinates bounded exponential-backoff retries and GPU error recovery for [HybridMetalRedrawer].
 *
 * All timer scheduling and frame-id bookkeeping run on the main thread; [retryCount] is guarded by
 * the redrawer's [stateCondition]. Off-main callers hop asynchronously via [WeakReference] so no
 * callback or timer can retain the redrawer or re-enter an active `render()` call.
 */
internal class HybridFrameRetryController(
    private val stateCondition: NSCondition,
    private val isDisposed: () -> Boolean,
    private val latestRequestedFrameId: () -> Int,
    private val highestResolvedFrameId: () -> Int,
    private val allocateFrameId: () -> Int,
    private val resolveFrame: (Int) -> Unit,
    private val markNeedsRedrawLocked: () -> Unit,
    private val canRetryLocked: () -> Boolean,
    private val canRecoverFromGpuErrorLocked: () -> Boolean,
    private val requestDisplay: () -> Boolean,
) {
    private var retryCount = 0
    private var lastHandledErrorFrameId = 0
    private var isRetryDrawScheduled = false
    private var pendingSyncRetry = false
    private var pendingRetryTimer: NSTimer? = null

    fun cancelPendingTimer() {
        pendingRetryTimer?.invalidate()
        pendingRetryTimer = null
        isRetryDrawScheduled = false
    }

    fun beginRenderAttempt(): Boolean {
        val isRetry = isRetryDrawScheduled
        cancelPendingTimer()
        return isRetry
    }

    fun resetRetryCountLocked() {
        retryCount = 0
    }

    fun markPendingSyncRetry() {
        pendingSyncRetry = true
    }

    fun clearPendingSyncRetry() {
        pendingSyncRetry = false
    }

    fun shouldWaitUntilCompletion(waitUntilCompletion: Boolean): Boolean =
        waitUntilCompletion || pendingSyncRetry

    fun markErrorFrameHandled(frameId: Int) {
        lastHandledErrorFrameId = frameId
    }

    private fun isRetryStale(frameId: Int): Boolean =
        isDisposed() || frameId != latestRequestedFrameId() || frameId <= highestResolvedFrameId()

    private fun canAttemptRetryLocked(incrementCount: Boolean): Boolean {
        markNeedsRedrawLocked()
        if (!canRetryLocked() || retryCount >= MAX_RETRY_COUNT) {
            retryCount = 0
            return false
        }
        if (incrementCount) retryCount++
        return true
    }

    fun scheduleRetry(frameId: Int, isSyncDraw: Boolean) {
        if (!NSThread.isMainThread) {
            val weakSelf = WeakReference(this)
            dispatch_async(dispatch_get_main_queue()) {
                weakSelf.get()?.scheduleRetry(frameId, isSyncDraw)
            }
            return
        }
        if (isRetryStale(frameId)) return
        if (isSyncDraw) pendingSyncRetry = true

        var attempt = 0
        val canRetry = stateCondition.doLocked {
            attempt = retryCount
            canAttemptRetryLocked(incrementCount = false)
        }
        cancelPendingTimer()
        if (!canRetry) {
            resolveFrame(frameId)
            return
        }

        val delaySeconds = minOf(
            INITIAL_RETRY_DELAY_SECONDS * (1 shl attempt),
            MAX_RETRY_DELAY_SECONDS,
        )
        val weakSelf = WeakReference(this)
        val timer = NSTimer(
            fireDate = NSDate.dateWithTimeIntervalSinceNow(delaySeconds),
            interval = 0.0,
            repeats = false,
            block = { weakSelf.get()?.fireRetryTimer(frameId) },
        )
        pendingRetryTimer = timer
        NSRunLoop.mainRunLoop.addTimer(timer, forMode = NSRunLoopCommonModes)
    }

    fun dispatchErrorRecoveryRetry(failedFrameId: Int, isSyncDraw: Boolean) {
        val weakSelf = WeakReference(this)
        dispatch_async(dispatch_get_main_queue()) {
            weakSelf.get()?.scheduleErrorRecoveryRetry(failedFrameId, isSyncDraw)
        }
    }

    private fun scheduleErrorRecoveryRetry(failedFrameId: Int, isSyncDraw: Boolean) {
        check(NSThread.isMainThread) {
            "HybridFrameRetryController.scheduleErrorRecoveryRetry() must be called on main thread"
        }
        if (
            isDisposed() ||
            failedFrameId == 0 ||
            failedFrameId != latestRequestedFrameId() ||
            failedFrameId == lastHandledErrorFrameId ||
            pendingRetryTimer != null ||
            isRetryDrawScheduled
        ) {
            return
        }
        val canRecover = stateCondition.doLocked {
            if (!canRecoverFromGpuErrorLocked()) {
                return@doLocked false
            }
            if (retryCount >= MAX_RETRY_COUNT) {
                retryCount = 0
                return@doLocked false
            }
            true
        }
        if (!canRecover) {
            resolveFrame(failedFrameId)
            return
        }
        lastHandledErrorFrameId = failedFrameId
        val retryFrameId = allocateFrameId()
        scheduleRetry(retryFrameId, isSyncDraw = isSyncDraw)
    }

    private fun fireRetryTimer(frameId: Int) {
        pendingRetryTimer = null
        if (isRetryStale(frameId)) return
        if (!stateCondition.doLocked { canAttemptRetryLocked(incrementCount = true) }) {
            resolveFrame(frameId)
            return
        }

        isRetryDrawScheduled = true
        if (!requestDisplay()) {
            // Core Animation ignores setNeedsDisplay() on empty/detached layers.
            isRetryDrawScheduled = false
            stateCondition.doLocked {
                markNeedsRedrawLocked()
                retryCount = 0
            }
            resolveFrame(frameId)
        }
    }

    private companion object {
        private const val MAX_RETRY_COUNT = 5
        private const val INITIAL_RETRY_DELAY_SECONDS = 0.032
        private const val MAX_RETRY_DELAY_SECONDS = 0.5
    }
}
