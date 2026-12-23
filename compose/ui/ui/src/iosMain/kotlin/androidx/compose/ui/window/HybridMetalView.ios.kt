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
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.viewinterop.InteropSyncTransaction
import kotlin.math.roundToInt
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectIsEmpty
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSTimer
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.Metal.MTLDeviceProtocol
import platform.Metal.MTLPixelFormatBGRA8Unorm
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIColor
import platform.UIKit.UITraitCollection
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIView
import platform.UIKit.UIViewMeta

internal class HybridMetalView(
    retrieveInteropTransaction: () -> InteropSyncTransaction,
    needsInteropSync: () -> Boolean,
    draw: (Canvas) -> Unit,
) : UIView(frame = CGRectZero.readValue()) {
    companion object : UIViewMeta() {
        @OptIn(BetaInteropApi::class)
        override fun layerClass(): ObjCClass = CAMetalLayer
    }

    private val device: MTLDeviceProtocol =
        MTLCreateSystemDefaultDevice()
            ?: throw IllegalStateException("Metal is not supported on this system")

    private val metalLayer: CAMetalLayer get() = layer as CAMetalLayer
    private var canvasBackground: Int = Color.TRANSPARENT
    private var isInitialized: Boolean = false
    private var isDisposed: Boolean = false
    private var hasValidDrawableSize: Boolean = false
    private var offWindowDrawableReleaseTimer: NSTimer? = null

    init {
        userInteractionEnabled = false

        metalLayer.also {
            @Suppress("USELESS_CAST")
            it.device = device as objcnames.protocols.MTLDeviceProtocol?

            it.pixelFormat = MTLPixelFormatBGRA8Unorm
            it.backgroundColor = UIColor.clearColor.CGColor
            // Skia Ganesh requires shader-read usage on the root render target for dst-reading blends and blur ops.
            it.framebufferOnly = false
            it.presentsWithTransaction = false
            it.allowsNextDrawableTimeout = true
            it.contentsScale = this.contentScaleFactor
        }
    }

    val holder: MetalViewHolder get() = HybridMetalViewHolder(this)

    val redrawer = HybridMetalRedrawer(
        metalLayer = metalLayer,
        retrieveInteropTransaction = retrieveInteropTransaction,
        needsInteropSync = needsInteropSync,
        requestDisplay = ::requestContainerDisplay,
        onOffWindowInflightDrained = {
            releaseOffWindowDrawables(alreadyDrained = true, allowPurge = true)
        },
    ) { canvas ->
        canvas.clear(canvasBackground)
        draw(canvas)
    }

    var canBeOpaque: Boolean
        get() = redrawer.canBeOpaque
        set(value) {
            redrawer.canBeOpaque = value
            updateCanvasBackgroundColor()
        }

    // Out of the window, the Skia context keeps its GPU memory until the view is disposed;
    // release it (along with any remaining swapchain drawables) when the system runs low on memory.
    private val memoryWarningListener = MemoryWarningListener {
        if (!isDisposed && window == null) {
            cancelOffWindowDrawableRelease()
            val drained = redrawer.releaseRenderingResources()
            releaseOffWindowDrawables(alreadyDrained = true, allowPurge = drained)
        }
    }

    init {
        updateCanvasBackgroundColor()
        isInitialized = true
    }

    override fun traitCollectionDidChange(previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)
        if (!isInitialized || isDisposed) return
        updateCanvasBackgroundColor()
        if (updateDisplayScale()) {
            val sizeChanged = updateMetalLayerSize()
            if (window != null && hasNonEmptyDrawableSize() && (sizeChanged || redrawer.needsRedraw)) {
                requestContainerDisplay()
            }
        }
    }

    private fun updateCanvasBackgroundColor() {
        canvasBackground = if (redrawer.canBeOpaque) {
            when (traitCollection.userInterfaceStyle) {
                UIUserInterfaceStyle.UIUserInterfaceStyleDark -> Color.BLACK
                UIUserInterfaceStyle.UIUserInterfaceStyleLight -> Color.WHITE
                else -> Color.TRANSPARENT
            }
        } else {
            Color.TRANSPARENT
        }
    }

    private fun updateDisplayScale(): Boolean {
        // WindowContext and ComposeSceneMediator derive scene pixel dimensions strictly from
        // window.screen.scale (not traitCollection.displayScale), so the Metal drawable scale must
        // stay locked to window.screen.scale whenever attached to a window.
        val scale = window?.screen?.scale?.takeIf { it > 0.0 } ?: return false
        if (contentScaleFactor == scale && metalLayer.contentsScale == scale) return false
        UIView.performWithoutAnimation {
            contentScaleFactor = scale
            metalLayer.contentsScale = scale
        }
        return true
    }

    private fun scheduleOffWindowDrawableRelease() {
        cancelOffWindowDrawableRelease()
        val weakSelf = WeakReference(this)
        val timer = NSTimer(
            fireDate = NSDate.dateWithTimeIntervalSinceNow(OFF_WINDOW_DRAWABLE_RELEASE_DELAY_SECONDS),
            interval = 0.0,
            repeats = false,
            block = { weakSelf.get()?.releaseOffWindowDrawables() },
        )
        offWindowDrawableReleaseTimer = timer
        NSRunLoop.mainRunLoop.addTimer(timer, forMode = NSRunLoopCommonModes)
    }

    private fun cancelOffWindowDrawableRelease() {
        offWindowDrawableReleaseTimer?.invalidate()
        offWindowDrawableReleaseTimer = null
    }

    private fun releaseOffWindowDrawables(
        alreadyDrained: Boolean = false,
        allowPurge: Boolean = true,
    ) {
        offWindowDrawableReleaseTimer = null
        if (isDisposed || window != null) return
        val canPurge = if (alreadyDrained) allowPurge else redrawer.drainForOffWindowPurge()
        if (!canPurge) return
        val (currentW, currentH) = metalLayer.drawableSize.useContents {
            IntIntPair(width.roundToInt(), height.roundToInt())
        }
        // CAMetalLayer silently ignores CGSizeZero (and owns layer.contents for its CAImageQueue,
        // so contents must never be cleared directly); shrinking drawableSize to 1x1 purges the pool.
        if (currentW > 1 || currentH > 1) {
            hasValidDrawableSize = false
            UIView.performWithoutAnimation {
                metalLayer.drawableSize = CGSizeMake(1.0, 1.0)
            }
            redrawer.onEmptyBounds()
        }
    }

    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        cancelOffWindowDrawableRelease()
        memoryWarningListener.dispose()
        redrawer.dispose()
    }

    private fun requestContainerDisplay(): Boolean {
        if (isDisposed) return false
        val container = metalLayer.superlayer ?: return false
        superview?.setNeedsDisplay()
        if (!container.needsDisplay()) {
            container.setNeedsDisplay()
        }
        return container.needsDisplay()
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (!isInitialized || isDisposed) return

        if (window == null) {
            redrawer.setAttachedToWindow(false)
            scheduleOffWindowDrawableRelease()
            return
        }

        cancelOffWindowDrawableRelease()
        updateDisplayScale()
        val sizeChanged = updateMetalLayerSize()
        redrawer.setAttachedToWindow(true)
        if (hasNonEmptyDrawableSize() && (sizeChanged || redrawer.needsRedraw)) {
            requestContainerDisplay()
        }
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        updateSizeAndRequestDisplayIfNeeded()
    }

    override fun setFrame(frame: CValue<CGRect>) {
        super.setFrame(frame)
        updateSizeAndRequestDisplayIfNeeded()
    }

    override fun setBounds(bounds: CValue<CGRect>) {
        super.setBounds(bounds)
        updateSizeAndRequestDisplayIfNeeded()
    }

    private fun hasNonEmptyDrawableSize(): Boolean = hasValidDrawableSize

    private fun updateSizeAndRequestDisplayIfNeeded() {
        if (!isInitialized || isDisposed) return
        val sizeChanged = updateMetalLayerSize()
        if (window != null && hasNonEmptyDrawableSize() && (sizeChanged || redrawer.needsRedraw)) {
            requestContainerDisplay()
        }
    }

    private fun updateMetalLayerSize(): Boolean {
        val (widthPx, heightPx) = if (CGRectIsEmpty(bounds)) {
            IntIntPair(0, 0)
        } else {
            bounds.useContents {
                IntIntPair(
                    (size.width * contentScaleFactor).roundToInt(),
                    (size.height * contentScaleFactor).roundToInt(),
                )
            }
        }
        val (currentW, currentH) = metalLayer.drawableSize.useContents {
            IntIntPair(width.roundToInt(), height.roundToInt())
        }
        if (widthPx <= 0 || heightPx <= 0) {
            hasValidDrawableSize = false
            if (currentW > 1 || currentH > 1) {
                // CAMetalLayer silently ignores CGSizeZero; shrinking to 1x1 purges large backbuffers.
                metalLayer.drawableSize = CGSizeMake(1.0, 1.0)
            }
            redrawer.onEmptyBounds()
            return false
        }
        val wasInvalid = !hasValidDrawableSize
        hasValidDrawableSize = true
        if (wasInvalid || currentW != widthPx || currentH != heightPx) {
            redrawer.onDrawableSizeChanging()
            metalLayer.drawableSize = CGSizeMake(widthPx.toDouble(), heightPx.toDouble())
            return true
        }
        return false
    }

    override fun canBecomeFirstResponder() = false
}

private const val OFF_WINDOW_DRAWABLE_RELEASE_DELAY_SECONDS = 0.5

private class HybridMetalViewHolder(
    private val metalView: HybridMetalView
) : MetalViewHolder {
    override val view: UIView get() = metalView
    override val redrawer: MetalRedrawer get() = metalView.redrawer
    override var canBeOpaque: Boolean by metalView::canBeOpaque
    override fun dispose() = metalView.dispose()
}
