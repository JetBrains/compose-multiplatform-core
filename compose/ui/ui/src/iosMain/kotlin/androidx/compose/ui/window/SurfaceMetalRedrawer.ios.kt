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
import androidx.compose.ui.uikit.utils.CMPDrawable
import androidx.compose.ui.uikit.utils.CMPMetalLayer
import androidx.compose.ui.util.trace
import androidx.compose.ui.viewinterop.InteropSyncTransaction
import kotlin.math.roundToInt
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.useContents
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Picture
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Surface
import org.jetbrains.skia.gpu.GpuContext
import org.jetbrains.skia.gpu.makeMetalContext
import org.jetbrains.skia.gpu.makeMetalTexture
import org.jetbrains.skiko.ExperimentalSkikoApi
import platform.Foundation.NSLock
import platform.Foundation.NSThread
import platform.IOSurface.IOSurfaceGetHeight
import platform.IOSurface.IOSurfaceGetWidth
import platform.Metal.MTLCommandQueueProtocol
import platform.Metal.MTLDeviceProtocol
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.dispatch_assert_queue
import platform.darwin.dispatch_async
import platform.darwin.dispatch_group_create
import platform.darwin.dispatch_group_enter
import platform.darwin.dispatch_group_leave
import platform.darwin.dispatch_group_wait
import platform.darwin.dispatch_queue_attr_make_with_qos_class
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_sync
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_USER_INTERACTIVE

// https://youtrack.jetbrains.com/issue/CMP-9722
// Copy of the class LegacyMetalRedrawer with a different layer.
// All changes made here must also be implemented in the `LegacyMetalRedrawer`.
internal class SurfaceMetalRedrawer(
    private val metalLayer: CMPMetalLayer,
    private var retrieveInteropTransaction: () -> InteropSyncTransaction,
    private var draw: (Canvas) -> Unit,
): MetalRedrawer {
    private val device = metalLayer.device as? MTLDeviceProtocol
        ?: throw IllegalStateException("MetalRedrawer requires MTLDevice")
    private val queue = getCachedCommandQueue(device)
    // Created for the first frame, and again after releaseRenderingResources closed it.
    @OptIn(ExperimentalSkikoApi::class)
    private var context: GpuContext? = null
    private val pictureRecorder = PictureRecorder()
    private val transactionQueue = InteropTransactionQueue()

    private val inflightCommandBuffersGroup = dispatch_group_create()
    // A guard flag to have proper assertion when draw() method is called recursively.
    private var isDrawRecursiveCall = false

    private var latestFrame = 0
    private var latestPresentedFrame = 0

    /**
     * Important! Thread safety instructions.
     *
     * Skiko Context and Surface are not thread-safe by default. All calls to these objects must
     * be synchronized. This is achieved by:
     * - The [renderAndPresentFrame] function never runs in parallel. To call it from the main
     * thread, we must wait until all tasks in the rendering dispatch queue are executed, which
     * guarantees that no new tasks are scheduled during this time, as they can only be scheduled
     * from the main thread. See [awaitRenderingQueueTasksCompletion].
     * - [disposeDrawableAssociatedResources] is used to clear skia surfaces, associated with
     * drawables. Call it in a thread-safe way.
     */
    private val renderingQueue =
        dispatch_queue_create(
            label = "RenderingDispatchQueue",
            attr = dispatch_queue_attr_make_with_qos_class(null, QOS_CLASS_USER_INTERACTIVE, 0)
        )

    // https://youtrack.jetbrains.com/issue/CMP-9722
    // Left here for compatibility reasons. Does not make any effect and must be removed.
    override var isForcedToPresentWithTransactionEveryFrame: Boolean = false

    override val hasInvalidations: Boolean
        get() = latestPresentedFrame < latestFrame

    private fun debugPendingState(): String =
        "latestFrame=$latestFrame latestPresentedFrame=$latestPresentedFrame " +
            "hasInvalidations=${latestPresentedFrame < latestFrame}"

    private fun debugLog(event: String, details: String = "") {
        val pendingState = if (NSThread.isMainThread) debugPendingState() else ""
        println(
            "BUGDBG:ios-keyboard-idle-flake owner=SurfaceMetalRedrawer " +
                "event=$event ${if (details.isEmpty()) "" else "$details "}$pendingState"
        )
    }

    /**
     * True if Metal layer can be opaque. In this case if no interop views are present, Metal
     * rendering will be optimized for direct-to-screen rendering.
     *
     * In some scenarios like using this layer as a canvas for dialog and popup layers, it's never the
     * case.
     */
    var canBeOpaque: Boolean = true
        set(value) {
            field = value

            updateLayerOpacity()
        }

    /**
     * `true` if Metal rendering is synchronized with changes of UIKit interop views, `false` otherwise
     */
    private var isInteropActive = false
        set(value) {
            if (field != value) {
                field = value
                // If active, make metalLayer transparent, opaque otherwise.
                // Rendering into an opaque CMPMetalLayer allows direct-to-screen optimization.
                updateLayerOpacity()
            }
        }

    private fun updateLayerOpacity() {
        metalLayer.setOpaque(!isInteropActive && canBeOpaque)
    }

    init {
        updateLayerOpacity()
    }

    private var isDisposed = false

    /**
     * Closes all Skia surfaces and render targets that are currently associated with drawables.
     */
    fun drainSkiaSurfaces() {
        check(NSThread.isMainThread) { "SurfaceMetalRedrawer.drainSkiaSurfaces() must be called on main thread" }
        debugLog("drainSkiaSurfaces begin")
        awaitRenderingQueueTasksCompletion("drainSkiaSurfaces")
        metalLayer.drainDrawables()
        disposeDrawableAssociatedResources(metalLayer.drawablesGeneration.toInt())
        debugLog("drainSkiaSurfaces end")
    }

    /**
     * Drains the drawables and closes the Skia context, which keeps GPU memory (offscreen layer
     * textures, glyph atlases) for as long as it lives. The next frame creates a new context.
     */
    @OptIn(ExperimentalSkikoApi::class)
    fun releaseRenderingResources() {
        drainSkiaSurfaces()
        context?.close()
        context = null
    }

    @OptIn(ExperimentalSkikoApi::class)
    override fun dispose() {
        check(!isDisposed) { "MetalRedrawer.dispose() was called more than once" }
        debugLog("dispose begin")
        isDisposed = true

        retrieveInteropTransaction = { InteropSyncTransaction.Empty }

        draw = { _ -> }

        releaseCachedCommandQueue(queue)

        awaitRenderingQueueTasksCompletion("dispose")
        disposeDrawableAssociatedResources(null)
        pictureRecorder.close()
        context?.close()
        context = null
        debugLog("dispose end")
    }

    private fun awaitRenderingQueueTasksCompletion(caller: String) {
        check(NSThread.isMainThread) { "MetalRedrawer.awaitRenderingQueueTasksCompletion() must be called on main thread" }
        debugLog("awaitRenderingQueueTasksCompletion begin", "caller=$caller")

        // Remove the currently scheduled frame, if any
        submitNextFrameForRenderLoop(null)
        debugLog("awaitRenderingQueueTasksCompletion scheduled frame removed")

        metalLayer.disableDrawableAcquisitionRetries = true
        debugLog("awaitRenderingQueueTasksCompletion dispatchSync begin")
        dispatch_sync(renderingQueue) {}
        debugLog("awaitRenderingQueueTasksCompletion dispatchSync end")
        metalLayer.disableDrawableAcquisitionRetries = false
        debugLog("awaitRenderingQueueTasksCompletion end", "caller=$caller")
    }

    override fun awaitRenderingCompletion() {
        awaitRenderingQueueTasksCompletion("awaitRenderingCompletion")
        disposeDrawableAssociatedResources(metalLayer.drawablesGeneration.toInt())
        // If an application enters the background, synchronously wait for inflightCommandBuffersGroup, as per
        // https://developer.apple.com/documentation/metal/gpu_devices_and_work_submission/preparing_your_metal_app_to_run_in_the_background?language=objc
        // Set the expiration time to 1 second to ensure that the main thread does not get stuck when the app is suspended.
        dispatch_group_wait(inflightCommandBuffersGroup, dispatch_time(DISPATCH_TIME_NOW, 1L * NSEC_PER_SEC.toLong()))
    }

    /**
     * Encodes the frame and presents it on the screen.
     *
     * @param waitUntilCompletion if `true`, the method will block the thread until the frame is
     * presented on the screen. If false, the method will just dispatch GPU workload and return.
     */
    override fun render(waitUntilCompletion: Boolean) =
        trace("SurfaceMetalRedrawer:draw") {
            check(NSThread.isMainThread) { "MetalRedrawer.draw() must be called on main thread" }
            check(!isDrawRecursiveCall) {
                "Attempt to call MetalRedrawer.draw() recursively which may lead to the PictureRecorder corruption."
            }

            isDrawRecursiveCall = true

            try {
                val (width, height) = metalLayer.drawableSize.useContents {
                    IntIntPair(width.roundToInt(), height.roundToInt())
                }

                if (width <= 0 || height <= 0) {
                    return@trace
                }

                // Perform timestep and record all draw commands into [Picture]
                val picture = trace("MetalRedrawer:draw:pictureRecording") {
                    pictureRecorder.beginRecording(
                        left = 0f,
                        top = 0f,
                        right = width.toFloat(),
                        bottom = height.toFloat()
                    ).also { canvas ->
                        draw(canvas)
                    }

                    pictureRecorder.finishRecordingAsPicture()
                }

                val transaction = retrieveInteropTransaction()
                isInteropActive = transaction.isInteropActive
                val index = transactionQueue.scheduleTransaction(transaction)
                val frameId = ++latestFrame

                val frame = Frame(
                    id = frameId,
                    picture = picture,
                    onDisplay = {
                        val previousPresentedFrame = latestPresentedFrame
                        transactionQueue.performScheduledTransactions(index)
                        latestPresentedFrame = maxOf(latestPresentedFrame, frameId)
                        debugLog(
                            "frame onDisplay",
                            "frame=$frameId transactionIndex=$index " +
                                "previousPresentedFrame=$previousPresentedFrame"
                        )
                    },
                    waitUntilCompletion = waitUntilCompletion
                )
                debugLog(
                    "frame created",
                    "frame=$frameId transactionIndex=$index waitUntilCompletion=$waitUntilCompletion"
                )

                if (waitUntilCompletion) {
                    awaitRenderingQueueTasksCompletion("render(waitUntilCompletion=true)")
                    renderAndPresentFrame(frame)
                } else {
                    if (submitNextFrameForRenderLoop(frame)) {
                        dispatch_async(renderingQueue) {
                            startRenderLoop()
                        }
                    }
                }
            } finally {
                isDrawRecursiveCall = false
            }
        }

    override fun performTransaction(transaction: InteropSyncTransaction) {
        check(NSThread.isMainThread) {
            "SurfaceMetalRedrawer.performTransaction() must be called on main thread"
        }
        // Preserve ordering with transactions scheduled by previously rendered frames.
        val index = transactionQueue.scheduleTransaction(transaction)
        transactionQueue.performScheduledTransactions(index)
    }

    private class Frame(
        val id: Int,
        val picture: Picture,
        val waitUntilCompletion: Boolean,
        val onDisplay: () -> Unit,
    ) {
        fun dispose() {
            picture.close()
        }
    }

    private var nextFrameForRenderLoop: Frame? = null
    private var isRenderLoopActive: Boolean = false
    private val nextFrameLock = NSLock()

    private fun getNextFrameForRenderLoop(): Frame? {
        dispatch_assert_queue(renderingQueue)

        var frame: Frame? = null

        nextFrameLock.doLocked {
            frame = nextFrameForRenderLoop
            if (nextFrameForRenderLoop != null) {
                nextFrameForRenderLoop = null
                isRenderLoopActive = true
            } else {
                isRenderLoopActive = false
            }
        }

        return frame
    }

    private fun submitNextFrameForRenderLoop(frame: Frame?): Boolean {
        check(NSThread.isMainThread)

        var isDrawing = false
        var discardedFrameId: Int? = null

        nextFrameLock.doLocked {
            val hasScheduledFrame = nextFrameForRenderLoop != null
            discardedFrameId = nextFrameForRenderLoop?.id
            nextFrameForRenderLoop?.dispose()
            nextFrameForRenderLoop = frame
            isDrawing = isRenderLoopActive || hasScheduledFrame
        }

        discardedFrameId?.let {
            debugLog(
                "scheduled frame discarded",
                "discardedFrame=$it incomingFrame=${frame?.id} isDrawing=$isDrawing"
            )
        }
        if (frame == null) {
            debugLog("scheduled frame slot cleared")
        }

        return !isDrawing
    }

    @OptIn(BetaInteropApi::class)
    private fun startRenderLoop() {
        dispatch_assert_queue(renderingQueue)

        var frame = getNextFrameForRenderLoop()
        while (frame != null) {
            autoreleasepool {
                renderAndPresentFrame(frame)
            }

            frame = getNextFrameForRenderLoop()
        }
    }

    @OptIn(ExperimentalSkikoApi::class)
    private fun getSkiaSurface(drawable: CMPDrawable): Surface? {
        (drawable.associatedSkiaSurface as? Surface)
            ?.takeIf { !it.isClosed }
            ?.let { return it }

        val context = context
            ?: makeMetalContext(device.objcPtr(), queue.objcPtr()).also { this.context = it }

        val texture = makeMetalTexture(
            width = IOSurfaceGetWidth(drawable.surface).toInt(),
            height = IOSurfaceGetHeight(drawable.surface).toInt(),
            texturePtr = drawable.drawableTexture().rawValue,
        )

        val surface = context.makeSurface(texture)

        if (surface == null) {
            texture.close()
            return null
        }

        drawable.associatedSkiaSurface = surface

        activeDrawableAssociatedResourcesDisposes.add {
            surface.close()
            texture.close()
        }

        return surface
    }

    private var activeDrawablesGeneration: Int? = null
    private val activeDrawableAssociatedResourcesDisposes = mutableListOf<() -> Unit>()
    private fun disposeDrawableAssociatedResources(generation: Int?) {
        if (activeDrawablesGeneration != generation || generation == null) {
            activeDrawableAssociatedResourcesDisposes.forEach {
                it.invoke()
            }
            activeDrawableAssociatedResourcesDisposes.clear()
            activeDrawablesGeneration = generation
        }
    }

    @OptIn(ExperimentalSkikoApi::class)
    private fun renderAndPresentFrame(frame: Frame) {
        debugLog(
            "renderAndPresentFrame begin",
            "frame=${frame.id} waitUntilCompletion=${frame.waitUntilCompletion} " +
                "thread=${if (NSThread.isMainThread) "main" else "rendering"}"
        )
        disposeDrawableAssociatedResources(generation = metalLayer.drawablesGeneration.toInt())

        val drawable = trace("MetalRedrawer:draw:nextDrawable") {
            metalLayer.nextDrawable()
        }

        if (drawable == null) {
            debugLog("frame dropped", "frame=${frame.id} reason=nextDrawable_nil")
            frame.dispose()
            return
        }

        val surface = getSkiaSurface(drawable)

        if (surface == null) {
            debugLog("frame dropped", "frame=${frame.id} reason=skia_surface_nil")
            frame.dispose()
            metalLayer.releaseDrawable(drawable)
            return
        }

        surface.canvas.drawPicture(frame.picture)
        frame.dispose()
        context?.submit()

        val commandBuffer = queue.commandBuffer()
        if (commandBuffer == null) {
            debugLog("frame dropped", "frame=${frame.id} reason=command_buffer_nil")
            metalLayer.releaseDrawable(drawable)
            return
        }

        commandBuffer.label = "Present"

        metalLayer.prepareDrawableForPresent(drawable, commandBuffer)

        dispatch_group_enter(inflightCommandBuffersGroup)
        commandBuffer.addScheduledHandler {
            dispatch_group_leave(inflightCommandBuffersGroup)
        }
        if (!frame.waitUntilCompletion) {
            commandBuffer.addScheduledHandler {
                metalLayer.presentDrawable(drawable, onDisplay = frame.onDisplay)
            }
        }
        commandBuffer.commit()
        debugLog("commandBuffer committed", "frame=${frame.id} waitUntilCompletion=${frame.waitUntilCompletion}")

        if (frame.waitUntilCompletion) {
            commandBuffer.waitUntilScheduled()
            debugLog("synchronous presentation requested", "frame=${frame.id}")
            metalLayer.presentDrawable(drawable, onDisplay = frame.onDisplay)
            commandBuffer.waitUntilCompleted()
            debugLog("synchronous commandBuffer completed", "frame=${frame.id}")
        }
    }

    private companion object {
        private class CachedCommandQueue(
            val queue: MTLCommandQueueProtocol,
            var refCount: Int = 1
        )

        /**
         * Cached command queue record. Assumed to be associated with default MTLDevice.
         */
        private var cachedCommandQueue: CachedCommandQueue? = null

        /**
         * Get an existing command queue associated with the device or create a new one and cache it.
         * Assumed to be run on the main thread.
         */
        private fun getCachedCommandQueue(device: MTLDeviceProtocol): MTLCommandQueueProtocol {
            check(NSThread.isMainThread) { "getCachedCommandQueue() must be called on main thread" }
            val cached = cachedCommandQueue
            if (cached != null) {
                cached.refCount++
                return cached.queue
            } else {
                val queue = device.newCommandQueue() ?: throw IllegalStateException("MTLDevice.newCommandQueue() returned null")
                cachedCommandQueue = CachedCommandQueue(queue)
                return queue
            }
        }

        /**
         * Release the cached command queue. Release the cache if refCount reaches 0.
         * Assumed to be run on the main thread.
         */
        private fun releaseCachedCommandQueue(queue: MTLCommandQueueProtocol) {
            check(NSThread.isMainThread) { "releaseCachedCommandQueue() must be called on main thread" }
            val cached = cachedCommandQueue ?: return
            if (cached.queue == queue) {
                cached.refCount--
                if (cached.refCount == 0) {
                    cachedCommandQueue = null
                }
            }
        }
    }

    /**
     * A ring-buffer queue that preserves the order of [InteropSyncTransaction.performTransaction]
     * calls relative to the draw order, even when GPU frames are presented out of order or dropped.
     *
     * When a frame is presented, [performScheduledTransactions] executes all transactions scheduled
     * up to and including that frame's index, in the original schedule order.
     *
     * If a newer frame is presented before an older one, its completion drains all pending
     * transactions including the older one, so each transaction is executed exactly once.
     */
    internal class InteropTransactionQueue {
        private val bufferLength = 16
        private var firstScheduledIndex: Long = 0
        private var lastScheduledIndex: Long = 0
        private val scheduledInteropSyncTransactions = Array<InteropSyncTransaction?>(bufferLength) { null }

        fun scheduleTransaction(transaction: InteropSyncTransaction): Long {
            if (!transaction.hasPendingActions) {
                return lastScheduledIndex - 1
            }
            val index = lastScheduledIndex
            lastScheduledIndex++
            if (index - firstScheduledIndex >= bufferLength) {
                // Overflow detected. Perform old transactions anyway
                performScheduledTransactions(firstScheduledIndex)
            }
            scheduledInteropSyncTransactions[(index % bufferLength).toInt()] = transaction
            return index
        }

        fun performScheduledTransactions(index: Long) {
            while (firstScheduledIndex <= index && firstScheduledIndex < lastScheduledIndex) {
                val arrayIndex = (firstScheduledIndex % bufferLength).toInt()
                firstScheduledIndex++
                scheduledInteropSyncTransactions[arrayIndex]?.performTransaction()
                scheduledInteropSyncTransactions[arrayIndex] = null
            }
        }
    }
}

private inline fun <T> NSLock.doLocked(block: () -> T): T {
    lock()

    try {
        return block()
    } finally {
        unlock()
    }
}
