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

import androidx.collection.IntIntPair
import androidx.compose.ui.uikit.utils.CMPMetalDrawablesHandler
import androidx.compose.ui.util.trace
import androidx.compose.ui.viewinterop.InteropSyncTransaction
import kotlin.math.roundToInt
import kotlinx.atomicfu.atomic
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.useContents
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Surface
import org.jetbrains.skia.gpu.GpuTexture
import org.jetbrains.skia.gpu.makeMetalTexture
import org.jetbrains.skiko.ExperimentalSkikoApi
import platform.Foundation.NSCondition
import platform.Foundation.NSLock
import platform.Foundation.NSThread
import platform.Metal.MTLCommandBufferProtocol
import platform.Metal.MTLCommandBufferStatusError
import platform.Metal.MTLDeviceProtocol
import platform.QuartzCore.CAMetalLayer
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.dispatch_assert_queue
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_group_create
import platform.darwin.dispatch_group_enter
import platform.darwin.dispatch_group_leave
import platform.darwin.dispatch_group_wait
import platform.darwin.dispatch_queue_attr_make_with_qos_class
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_sync
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_USER_INTERACTIVE

/**
 * Hybrid `CAMetalLayer` redrawer that renders Compose-only frames asynchronously on
 * [renderingQueue] (enabling Core Animation direct-to-display) and switches to main-thread
 * `presentsWithTransaction` rendering when synchronous draws or UIKit interop synchronization
 * are required.
 *
 * Retry backoff and background-safe context lifecycle/disposal are delegated to
 * [HybridFrameRetryController], [HybridMetalContextLifecycle], and
 * [PendingForegroundContextDisposal] in `HybridMetalRecovery.ios.kt`.
 */
@OptIn(ExperimentalSkikoApi::class, BetaInteropApi::class)
internal class HybridMetalRedrawer(
    private val metalLayer: CAMetalLayer,
    private var retrieveInteropTransaction: () -> InteropSyncTransaction,
    private var needsInteropSync: () -> Boolean,
    private var requestDisplay: () -> Boolean = {
        metalLayer.superlayer?.let {
            it.setNeedsDisplay()
            it.needsDisplay()
        } == true
    },
    private var onOffWindowInflightDrained: () -> Unit = {},
    private var draw: (Canvas) -> Unit,
) : MetalRedrawer {
    private val metalDrawablesHandler = CMPMetalDrawablesHandler(metalLayer)

    @Suppress("USELESS_CAST")
    private val device = metalLayer.device as MTLDeviceProtocol?
        ?: throw IllegalStateException("CAMetalLayer.device can not be null")
    private val queue = CachedMetalCommandQueue.acquire(device)
    private val contextLifecycle = HybridMetalContextLifecycle(device, queue)
    private val pictureRecorder = PictureRecorder()
    private val inflightCommandBuffersGroup = dispatch_group_create()

    private val renderingQueue = dispatch_queue_create(
        label = "HybridRenderingDispatchQueue",
        attr = dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_USER_INTERACTIVE, 0),
    )

    // Lock order is strictly submitLock -> stateCondition.
    // submitLock serializes async GPU encoding/submission against setInBackground(true) and
    // setAttachedToWindow(false) without blocking main-thread render() or completion callbacks.
    private val submitLock = NSLock()
    private val stateCondition = NSCondition()
    private var nextFrameForRenderLoop: AsyncFrame? = null
    private var isRenderLoopScheduled = false
    private var inflightCommandBuffers = 0
    private var isAttachedToWindow = false
    private var isInBackground = false
    private var isBarrierActive = false
    private var isDisposed = false
    private var needsRedrawFlag = false
    private var needsContextReset = false
    private var notifyOffWindowPurgeOnInflightDrained = false
    private var releaseResourcesOnInflightDrained = false

    internal var inflightWaitTimeoutNanos: Long = 1L * NSEC_PER_SEC.toLong()

    private var isDrawRecursiveCall = false
    private var isPictureRecorderCloseDeferred = false
    private var isEmptyBounds = false
    private var currentPresentsWithTransaction = false
    private var latestRequestedFrameId = 0

    private val highestResolvedFrameId = atomic(0)
    private val sizeGeneration = atomic(0)
    private val cancelGeneration = atomic(0)

    private val retryController = HybridFrameRetryController(
        stateCondition = stateCondition,
        isDisposed = { isDisposed },
        latestRequestedFrameId = { latestRequestedFrameId },
        highestResolvedFrameId = { highestResolvedFrameId.value },
        allocateFrameId = { ++latestRequestedFrameId },
        resolveFrame = ::resolveFrame,
        markNeedsRedrawLocked = { needsRedrawFlag = true },
        canRetryLocked = { isAttachedToWindow && !isInBackground },
        canRecoverFromGpuErrorLocked = { needsRedrawFlag && isAttachedToWindow && !isInBackground },
        requestDisplay = { requestDisplay() },
    )

    internal val hasGpuContext: Boolean
        get() = contextLifecycle.hasGpuContext

    internal var resourceReleaseCount: Int = 0
        private set

    internal var synchronousRenderCount: Int = 0
        private set

    internal val activeInflightCommandBuffersCount: Int
        get() = stateCondition.doLocked { inflightCommandBuffers }

    override val needsRedraw: Boolean
        get() = stateCondition.doLocked { needsRedrawFlag }

    override var isForcedToPresentWithTransactionEveryFrame: Boolean = false

    override val hasInvalidations: Boolean
        get() = highestResolvedFrameId.value < latestRequestedFrameId

    var canBeOpaque: Boolean = true
        set(value) {
            field = value
            updateLayerOpacity()
        }

    private var isInteropActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateLayerOpacity()
            }
        }

    init {
        updateLayerOpacity()
    }

    private fun checkMainThread(method: String) {
        check(NSThread.isMainThread) { "HybridMetalRedrawer.$method() must be called on main thread" }
    }

    private fun updateLayerOpacity() {
        metalLayer.setOpaque(!isInteropActive && canBeOpaque)
    }

    private fun setPresentsWithTransaction(enabled: Boolean) {
        if (currentPresentsWithTransaction == enabled) return
        metalLayer.presentsWithTransaction = enabled
        currentPresentsWithTransaction = enabled
    }

    private fun resetContextIfNeededWithNoInflight() {
        val appInBackground = NSThread.isMainThread && isApplicationInBackground()
        val shouldReset = stateCondition.doLocked {
            if (!needsContextReset || inflightCommandBuffers != 0 || isInBackground || appInBackground) {
                return@doLocked false
            }
            needsContextReset = false
            true
        }
        if (shouldReset) {
            contextLifecycle.closeNow()
        }
    }

    private fun resolveFrame(frameId: Int) {
        while (true) {
            val current = highestResolvedFrameId.value
            if (frameId <= current) return
            if (highestResolvedFrameId.compareAndSet(current, frameId)) return
        }
    }

    fun setAttachedToWindow(attached: Boolean) {
        checkMainThread("setAttachedToWindow")
        if (isDisposed) return
        if (attached) {
            stateCondition.doLocked {
                isAttachedToWindow = true
                notifyOffWindowPurgeOnInflightDrained = false
                releaseResourcesOnInflightDrained = false
            }
        } else {
            retryController.cancelPendingTimer()
            submitLock.doLocked {
                suspendPendingFrames { isAttachedToWindow = false }
            }
        }
    }

    override fun setInBackground(inBackground: Boolean) {
        checkMainThread("setInBackground")
        if (isDisposed) return
        if (inBackground) {
            retryController.cancelPendingTimer()
            submitLock.doLocked {
                suspendPendingFrames { isInBackground = true }
            }
        } else {
            stateCondition.doLocked { isInBackground = false }
        }
    }

    override fun resetRetryCount() {
        checkMainThread("resetRetryCount")
        if (isDisposed) return
        stateCondition.doLocked { retryController.resetRetryCountLocked() }
    }

    private inline fun suspendPendingFrames(updateStateLocked: () -> Unit) {
        val hadInvalidations = hasInvalidations
        cancelGeneration.incrementAndGet()
        var droppedFrame: AsyncFrame? = null
        stateCondition.doLocked {
            updateStateLocked()
            droppedFrame = nextFrameForRenderLoop
            nextFrameForRenderLoop = null
            if (hadInvalidations || droppedFrame != null) {
                needsRedrawFlag = true
                retryController.resetRetryCountLocked()
            }
            stateCondition.broadcast()
        }
        droppedFrame?.dispose()
        if (hadInvalidations) resolveFrame(latestRequestedFrameId)
    }

    fun onDrawableSizeChanging() {
        checkMainThread("onDrawableSizeChanging")
        if (isDisposed) return
        isEmptyBounds = false
        sizeGeneration.incrementAndGet()
        stateCondition.doLocked { needsRedrawFlag = true }
    }

    fun onEmptyBounds() {
        checkMainThread("onEmptyBounds")
        if (isDisposed) return
        isEmptyBounds = true
        sizeGeneration.incrementAndGet()
        retryController.cancelPendingTimer()
        stateCondition.doLocked {
            nextFrameForRenderLoop?.dispose()
            nextFrameForRenderLoop = null
            needsRedrawFlag = true
            retryController.resetRetryCountLocked()
            stateCondition.broadcast()
        }
        resolveFrame(latestRequestedFrameId)
    }

    private fun awaitRenderingQueueTasksCompletion() {
        checkMainThread("awaitRenderingQueueTasksCompletion")
        stateCondition.doLocked {
            nextFrameForRenderLoop?.dispose()
            nextFrameForRenderLoop = null
            isBarrierActive = true
            stateCondition.broadcast()
        }
        try {
            dispatch_sync(renderingQueue) {}
        } finally {
            stateCondition.doLocked { isBarrierActive = false }
        }
        resolveFrame(latestRequestedFrameId)
    }

    private fun waitForInflightCommandBuffers(): Boolean {
        val timedOut = dispatch_group_wait(
            inflightCommandBuffersGroup,
            dispatch_time(DISPATCH_TIME_NOW, inflightWaitTimeoutNanos),
        ) != 0L
        return !timedOut && stateCondition.doLocked { inflightCommandBuffers == 0 }
    }

    private fun drainRenderingPipeline(): Boolean {
        retryController.cancelPendingTimer()
        if (hasInvalidations) {
            stateCondition.doLocked {
                needsRedrawFlag = true
                retryController.resetRetryCountLocked()
            }
        }
        awaitRenderingQueueTasksCompletion()
        return waitForInflightCommandBuffers()
    }

    private fun attachHandlersAndCommitCommandBuffer(
        commandBuffer: MTLCommandBufferProtocol,
        frameId: Int,
        resolveOnSchedule: Boolean = false,
        isSyncDraw: Boolean = false,
    ) {
        if (resolveOnSchedule) {
            commandBuffer.addScheduledHandler { resolveFrame(frameId) }
        }
        commandBuffer.addCompletedHandler { buffer ->
            val hadError = buffer?.status == MTLCommandBufferStatusError
            onInflightCommandBufferFinished(
                hadError = hadError,
                completedSuccessfully = !hadError,
                frameId = frameId,
                isSyncDraw = isSyncDraw,
            )
        }
        commandBuffer.commit()
    }

    private fun onInflightCommandBufferFinished(
        hadError: Boolean = false,
        completedSuccessfully: Boolean = false,
        frameId: Int = 0,
        isSyncDraw: Boolean = false,
    ) {
        var deferredCleanup: (() -> Unit)? = null
        var shouldScheduleErrorRetry = false
        var shouldNotifyOffWindowPurge = false
        var shouldReleaseOffWindowResources = false
        stateCondition.doLocked {
            inflightCommandBuffers--
            if (completedSuccessfully) {
                retryController.resetRetryCountLocked()
            } else if (hadError) {
                needsContextReset = true
                if (!isDisposed) {
                    needsRedrawFlag = true
                    shouldScheduleErrorRetry = isAttachedToWindow && !isInBackground
                }
            }
            if (inflightCommandBuffers == 0) {
                if (isDisposed) {
                    deferredCleanup = contextLifecycle.takeDeferredCleanupLocked(
                        shouldGuardBackgroundClose = needsContextReset,
                    )
                } else {
                    if (!isAttachedToWindow) {
                        shouldNotifyOffWindowPurge = notifyOffWindowPurgeOnInflightDrained
                        shouldReleaseOffWindowResources = releaseResourcesOnInflightDrained
                    }
                    notifyOffWindowPurgeOnInflightDrained = false
                    releaseResourcesOnInflightDrained = false
                }
            }
            stateCondition.broadcast()
        }
        dispatch_group_leave(inflightCommandBuffersGroup)
        if (shouldScheduleErrorRetry) {
            retryController.dispatchErrorRecoveryRetry(frameId, isSyncDraw = isSyncDraw)
        }
        if (shouldNotifyOffWindowPurge || shouldReleaseOffWindowResources) {
            dispatch_async(dispatch_get_main_queue()) {
                handleDeferredOffWindowDrainOnMain(
                    releaseResources = shouldReleaseOffWindowResources,
                )
            }
        }
        deferredCleanup?.invoke()
    }

    private fun handleDeferredOffWindowDrainOnMain(releaseResources: Boolean) {
        checkMainThread("handleDeferredOffWindowDrainOnMain")
        if (isDisposed) return
        val stillIdleOffWindow = stateCondition.doLocked {
            !isDisposed && !isAttachedToWindow && inflightCommandBuffers == 0
        }
        if (!stillIdleOffWindow) return
        if (releaseResources) {
            releaseRenderingResources()
        } else {
            resetContextIfNeededWithNoInflight()
        }
        onOffWindowInflightDrained()
    }

    override fun awaitRenderingCompletion() {
        checkMainThread("awaitRenderingCompletion")
        if (drainRenderingPipeline()) {
            resetContextIfNeededWithNoInflight()
        }
    }

    internal fun drainForOffWindowPurge(): Boolean {
        checkMainThread("drainForOffWindowPurge")
        if (isDisposed) return false
        var drained = drainRenderingPipeline()
        if (!drained) {
            drained = stateCondition.doLocked {
                if (inflightCommandBuffers == 0) {
                    true
                } else {
                    if (!isDisposed && !isAttachedToWindow) {
                        notifyOffWindowPurgeOnInflightDrained = true
                    }
                    false
                }
            }
        }
        if (drained) {
            resetContextIfNeededWithNoInflight()
        }
        return drained
    }

    fun releaseRenderingResources(): Boolean {
        checkMainThread("releaseRenderingResources")
        if (isDisposed) return false
        if (!drainRenderingPipeline()) {
            val drainedAfterRace = stateCondition.doLocked {
                if (inflightCommandBuffers == 0) {
                    true
                } else {
                    needsContextReset = true
                    if (!isDisposed && !isAttachedToWindow) {
                        releaseResourcesOnInflightDrained = true
                        notifyOffWindowPurgeOnInflightDrained = true
                    }
                    false
                }
            }
            if (!drainedAfterRace) return false
        }
        val appInBackground = isApplicationInBackground()
        if (stateCondition.doLocked { (isInBackground || appInBackground) && needsContextReset }) {
            return true
        }
        contextLifecycle.closeNow()
        stateCondition.doLocked { needsContextReset = false }
        resourceReleaseCount++
        return true
    }

    override fun dispose() {
        checkMainThread("dispose")
        check(!isDisposed) { "MetalRedrawer.dispose() was called more than once" }
        stateCondition.doLocked {
            isDisposed = true
            needsRedrawFlag = false
            notifyOffWindowPurgeOnInflightDrained = false
            releaseResourcesOnInflightDrained = false
            stateCondition.broadcast()
        }
        retryController.cancelPendingTimer()

        retrieveInteropTransaction = { InteropSyncTransaction.Empty }
        needsInteropSync = { false }
        requestDisplay = { false }
        onOffWindowInflightDrained = {}
        draw = { _ -> }

        awaitRenderingQueueTasksCompletion()
        if (isDrawRecursiveCall) {
            isPictureRecorderCloseDeferred = true
        } else {
            pictureRecorder.close()
        }

        contextLifecycle.disposeOrDefer(
            stateCondition = stateCondition,
            waitForInflight = { waitForInflightCommandBuffers() },
            hasInflightLocked = { inflightCommandBuffers != 0 },
            isInBackgroundLocked = { isInBackground },
            needsContextResetLocked = { needsContextReset },
            clearNeedsContextResetLocked = { needsContextReset = false },
        )
    }

    private fun recordPicture(width: Float, height: Float): Picture? =
        trace("MetalRedrawer:draw:pictureRecording") {
            val canvas = pictureRecorder.beginRecording(0f, 0f, width, height)
            val picture = try {
                draw(canvas)
                pictureRecorder.finishRecordingAsPicture()
            } catch (t: Throwable) {
                pictureRecorder.finishRecordingAsPicture().close()
                resolveFrame(latestRequestedFrameId)
                throw t
            }
            if (isDisposed) {
                picture.close()
                null
            } else {
                picture
            }
        }

    override fun render(waitUntilCompletion: Boolean) =
        trace("HybridMetalRedrawer:draw") {
            checkMainThread("render")
            if (isDisposed) return@trace
            check(!isDrawRecursiveCall) {
                "Attempt to call MetalRedrawer.draw() recursively which may lead to the PictureRecorder corruption."
            }

            isDrawRecursiveCall = true
            val isRetry = retryController.beginRenderAttempt()

            try {
                val inBackground = stateCondition.doLocked {
                    if (!isRetry) retryController.resetRetryCountLocked()
                    if (isInBackground) needsRedrawFlag = true
                    isInBackground
                }
                if (inBackground) {
                    if (waitUntilCompletion) retryController.markPendingSyncRetry()
                    resolveFrame(latestRequestedFrameId)
                    return@trace
                }

                val (width, height) = metalLayer.drawableSize.useContents {
                    IntIntPair(width.roundToInt(), height.roundToInt())
                }
                if (isEmptyBounds || width <= 0 || height <= 0) {
                    // Drain Compose scene draw/interop invalidations without touching Metal so
                    // collapsed containers do not hang waitForIdle() or present stale drawables.
                    val emptyPicture = recordPicture(0f, 0f) ?: return@trace
                    emptyPicture.close()
                    if (needsInteropSync() || isInteropActive) {
                        val transaction = retrieveInteropTransaction()
                        try {
                            transaction.performTransaction()
                        } finally {
                            if (!transaction.isInteropActive) isInteropActive = false
                        }
                        if (isDisposed) return@trace
                    }
                    stateCondition.doLocked {
                        needsRedrawFlag = true
                        retryController.resetRetryCountLocked()
                    }
                    if (waitUntilCompletion) retryController.markPendingSyncRetry()
                    resolveFrame(latestRequestedFrameId)
                    return@trace
                }

                val picture = recordPicture(width.toFloat(), height.toFloat()) ?: return@trace

                stateCondition.doLocked { needsRedrawFlag = false }

                val effectiveWaitUntilCompletion =
                    retryController.shouldWaitUntilCompletion(waitUntilCompletion)
                val hasInterop = needsInteropSync()
                val useTransactedPath = effectiveWaitUntilCompletion ||
                    isForcedToPresentWithTransactionEveryFrame ||
                    isInteropActive ||
                    hasInterop

                if (!useTransactedPath) {
                    setPresentsWithTransaction(false)
                    val frame = AsyncFrame(
                        picture = picture,
                        width = width,
                        height = height,
                        sizeGeneration = sizeGeneration.value,
                        cancelGeneration = cancelGeneration.value,
                        frameId = ++latestRequestedFrameId,
                    )
                    if (submitNextFrameForRenderLoop(frame)) {
                        dispatch_async(renderingQueue) { startRenderLoop() }
                    }
                } else {
                    val needsSwitch = !currentPresentsWithTransaction
                    if (needsSwitch || stateCondition.doLocked { needsContextReset }) {
                        if (needsSwitch) awaitRenderingQueueTasksCompletion()
                        if (!waitForInflightCommandBuffers()) {
                            picture.close()
                            retryController.scheduleRetry(
                                frameId = ++latestRequestedFrameId,
                                isSyncDraw = effectiveWaitUntilCompletion,
                            )
                            return@trace
                        }
                        resetContextIfNeededWithNoInflight()
                        if (needsSwitch) setPresentsWithTransaction(true)
                    }

                    if (hasInterop) isInteropActive = true
                    if (effectiveWaitUntilCompletion) synchronousRenderCount++
                    renderTransactedOnMainThread(
                        picture = picture,
                        waitUntilCompletion = effectiveWaitUntilCompletion,
                        frameId = ++latestRequestedFrameId,
                    )
                }
            } finally {
                isDrawRecursiveCall = false
                if (isPictureRecorderCloseDeferred) {
                    isPictureRecorderCloseDeferred = false
                    pictureRecorder.close()
                }
            }
        }

    override fun performTransaction(transaction: InteropSyncTransaction) {
        checkMainThread("performTransaction")
        transaction.performTransaction()
    }

    private fun renderTransactedOnMainThread(
        picture: Picture,
        waitUntilCompletion: Boolean,
        frameId: Int,
    ) = autoreleasepool {
        val drawable = try {
            trace("MetalRedrawer:draw:nextDrawable") { metalDrawablesHandler.nextDrawable() }
        } catch (t: Throwable) {
            picture.close()
            resolveFrame(frameId)
            throw t
        }
        encodeAndCommitDrawable(
            drawable = drawable,
            picture = picture,
            frameId = frameId,
            waitUntilCompletion = waitUntilCompletion,
        )
    }

    private fun encodeAndCommitDrawable(
        drawable: COpaquePointer?,
        picture: Picture,
        frameId: Int,
        waitUntilCompletion: Boolean = false,
        asyncFrame: AsyncFrame? = null,
    ) {
        val transacted = asyncFrame == null
        var ownedDrawable = drawable
        var texture: GpuTexture? = null
        var surface: Surface? = null
        var pictureClosed = false
        var drewIntoSurface = false
        var enteredInflight = false
        var committed = false
        var presented = false
        var shouldRetry = false
        try {
            if (drawable == null) {
                shouldRetry = true
                return
            }
            val texW = metalDrawablesHandler.drawableTextureWidth(drawable).toInt()
            val texH = metalDrawablesHandler.drawableTextureHeight(drawable).toInt()
            val sizeValid = if (asyncFrame == null) {
                texW > 0 && texH > 0
            } else {
                texW == asyncFrame.width && texH == asyncFrame.height
            }
            if (!sizeValid) {
                shouldRetry = true
                return
            }

            // Allocate before context.submit() so a null commandBuffer leaves no untracked GPU work.
            val commandBuffer = queue.commandBuffer()
            if (commandBuffer == null) {
                shouldRetry = true
                return
            }
            commandBuffer.label = "Present"

            fun encodeAndSubmit(onSubmitted: () -> Unit) {
                val backendTexture = makeMetalTexture(
                    width = texW,
                    height = texH,
                    texturePtr = metalDrawablesHandler.drawableTexture(drawable).rawValue,
                )
                texture = backendTexture
                val gpuContext = contextLifecycle.getOrCreate()
                val skiaSurface = gpuContext.makeSurface(backendTexture)
                if (skiaSurface == null) {
                    shouldRetry = true
                    return
                }
                surface = skiaSurface

                trace("MetalRedrawer:draw:encodeAndPresent") {
                    drewIntoSurface = true
                    skiaSurface.canvas.drawPicture(picture)
                    picture.close()
                    pictureClosed = true

                    gpuContext.submit()
                    drewIntoSurface = false
                    skiaSurface.close()
                    surface = null
                    backendTexture.close()
                    texture = null

                    stateCondition.doLocked {
                        inflightCommandBuffers++
                        dispatch_group_enter(inflightCommandBuffersGroup)
                    }
                    enteredInflight = true
                    onSubmitted()
                }
            }

            if (asyncFrame == null) {
                encodeAndSubmit {
                    attachHandlersAndCommitCommandBuffer(
                        commandBuffer,
                        frameId = frameId,
                        isSyncDraw = waitUntilCompletion,
                    )
                    committed = true

                    trace("MetalRedrawer:draw:waitTransaction") { commandBuffer.waitUntilScheduled() }
                    if (commandBuffer.status == MTLCommandBufferStatusError) {
                        retryController.markErrorFrameHandled(frameId)
                        stateCondition.doLocked {
                            needsRedrawFlag = true
                            needsContextReset = true
                        }
                        shouldRetry = true
                        return@encodeAndSubmit
                    }

                    val toPresent = ownedDrawable!!
                    ownedDrawable = null
                    metalDrawablesHandler.presentDrawable(toPresent)
                    presented = true
                    if (!waitUntilCompletion) {
                        retryController.clearPendingSyncRetry()
                    }

                    // Leave UIKit changes with their owner until the matching frame can be presented.
                    val transaction = retrieveInteropTransaction()
                    try {
                        transaction.performTransaction()
                    } finally {
                        if (!transaction.isInteropActive) isInteropActive = false
                    }

                    if (waitUntilCompletion) {
                        trace("MetalRedrawer:draw:waitUntilCompleted") { commandBuffer.waitUntilCompleted() }
                        if (commandBuffer.status == MTLCommandBufferStatusError) {
                            retryController.markPendingSyncRetry()
                            stateCondition.doLocked {
                                needsRedrawFlag = true
                                needsContextReset = true
                            }
                        } else {
                            retryController.clearPendingSyncRetry()
                        }
                    }
                }
            } else {
                // Serialize async context reset, Skia encoding, and Metal submission against
                // setInBackground(true) and setAttachedToWindow(false) so aborted frames never
                // record unflushed GrOpsTasks into GpuContext.
                submitLock.doLocked {
                    val canSubmit = stateCondition.doLocked {
                        when {
                            shouldAbortAsyncLocked() -> false
                            asyncFrame.cancelGeneration != cancelGeneration.value -> false
                            asyncFrame.sizeGeneration != sizeGeneration.value -> {
                                shouldRetry = true
                                false
                            }
                            needsContextReset && inflightCommandBuffers != 0 -> {
                                shouldRetry = true
                                false
                            }
                            else -> true
                        }
                    }
                    if (!canSubmit) return@doLocked

                    resetContextIfNeededWithNoInflight()
                    encodeAndSubmit {
                        val toPresent = ownedDrawable!!
                        ownedDrawable = null
                        metalDrawablesHandler.scheduleDrawablePresentation(toPresent, commandBuffer)
                        attachHandlersAndCommitCommandBuffer(
                            commandBuffer,
                            frameId = frameId,
                            resolveOnSchedule = true,
                        )
                        committed = true
                    }
                }
            }
        } finally {
            if (enteredInflight && !committed) onInflightCommandBufferFinished()
            if (drewIntoSurface) stateCondition.doLocked { needsContextReset = true }
            surface?.close()
            texture?.close()
            ownedDrawable?.let { metalDrawablesHandler.releaseDrawable(it) }
            if (!pictureClosed) picture.close()
            when {
                presented -> resolveFrame(frameId)
                !transacted && committed -> Unit // Resolved by addScheduledHandler.
                shouldRetry -> retryController.scheduleRetry(
                    frameId = frameId,
                    isSyncDraw = transacted && waitUntilCompletion,
                )
                else -> resolveFrame(frameId)
            }
        }
    }

    private class AsyncFrame(
        val picture: Picture,
        val width: Int,
        val height: Int,
        val sizeGeneration: Int,
        val cancelGeneration: Int,
        val frameId: Int,
    ) {
        private var disposed = false

        fun dispose() {
            if (!disposed) {
                disposed = true
                picture.close()
            }
        }
    }

    private fun shouldAbortAsyncLocked(): Boolean = when {
        isDisposed || isBarrierActive -> true
        isInBackground || !isAttachedToWindow -> {
            needsRedrawFlag = true
            true
        }
        else -> false
    }

    private fun acquireNextFrameForRenderLoop(): AsyncFrame? {
        dispatch_assert_queue(renderingQueue)
        return stateCondition.doLocked {
            var frame: AsyncFrame? = null
            while (true) {
                val pending = nextFrameForRenderLoop
                if (pending == null) {
                    isRenderLoopScheduled = false
                    break
                }
                val aborting = isDisposed || isBarrierActive || isInBackground || !isAttachedToWindow
                val hasCapacity = if (needsContextReset) {
                    inflightCommandBuffers == 0
                } else {
                    inflightCommandBuffers < MAX_INFLIGHT_ASYNC_FRAMES
                }
                if (aborting || hasCapacity) {
                    nextFrameForRenderLoop = null
                    frame = pending
                    break
                }
                stateCondition.wait()
            }
            frame
        }
    }

    private fun submitNextFrameForRenderLoop(frame: AsyncFrame): Boolean {
        checkMainThread("submitNextFrameForRenderLoop")
        return stateCondition.doLocked {
            nextFrameForRenderLoop?.dispose()
            nextFrameForRenderLoop = frame
            if (!isRenderLoopScheduled) {
                isRenderLoopScheduled = true
                true
            } else {
                stateCondition.broadcast()
                false
            }
        }
    }

    private fun startRenderLoop() {
        dispatch_assert_queue(renderingQueue)
        var exitedNormally = false
        try {
            var frame = acquireNextFrameForRenderLoop()
            while (frame != null) {
                autoreleasepool { renderAndPresentAsync(frame) }
                frame = acquireNextFrameForRenderLoop()
            }
            exitedNormally = true
        } finally {
            if (!exitedNormally) {
                val shouldRedispatch = stateCondition.doLocked {
                    if (nextFrameForRenderLoop != null && !isDisposed) {
                        true
                    } else {
                        isRenderLoopScheduled = false
                        false
                    }
                }
                if (shouldRedispatch) {
                    dispatch_async(renderingQueue) { startRenderLoop() }
                }
            }
        }
    }

    private fun renderAndPresentAsync(initialFrame: AsyncFrame) {
        var frame = initialFrame
        var ownedDrawable: COpaquePointer? = null
        var shouldRetry = false
        var handedOff = false
        try {
            if (stateCondition.doLocked {
                    shouldAbortAsyncLocked() || frame.cancelGeneration != cancelGeneration.value
                }
            ) {
                return
            }
            if (frame.sizeGeneration != sizeGeneration.value) {
                shouldRetry = true
                return
            }

            val drawable = trace("MetalRedrawer:draw:nextDrawable") {
                metalDrawablesHandler.nextDrawable()
            }
            if (drawable == null) {
                shouldRetry = true
                return
            }
            ownedDrawable = drawable

            // Re-check lifecycle and swap to any fresher coalesced frame that arrived during nextDrawable().
            val aborted = stateCondition.doLocked {
                if (shouldAbortAsyncLocked()) return@doLocked true
                nextFrameForRenderLoop?.let { newer ->
                    nextFrameForRenderLoop = null
                    frame.dispose()
                    frame = newer
                }
                frame.cancelGeneration != cancelGeneration.value
            }
            if (aborted) return
            if (frame.sizeGeneration != sizeGeneration.value) {
                shouldRetry = true
                return
            }

            ownedDrawable = null
            handedOff = true
            encodeAndCommitDrawable(
                drawable = drawable,
                picture = frame.picture,
                frameId = frame.frameId,
                asyncFrame = frame,
            )
        } finally {
            if (!handedOff) {
                ownedDrawable?.let { metalDrawablesHandler.releaseDrawable(it) }
                frame.dispose()
                if (shouldRetry) {
                    retryController.scheduleRetry(frame.frameId, isSyncDraw = false)
                } else {
                    resolveFrame(frame.frameId)
                }
            }
        }
    }

    private companion object {
        private const val MAX_INFLIGHT_ASYNC_FRAMES = 2
    }
}
