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

import androidx.compose.ui.uikit.utils.CMPContainerView
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.unit.toDpSize
import kotlin.math.max
import kotlinx.cinterop.CValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectEqualToRect
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSize
import platform.QuartzCore.CALayer
import platform.UIKit.UIColor
import platform.UIKit.UIEvent
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UISceneActivationStateBackground
import platform.UIKit.UISceneActivationStateUnattached
import platform.UIKit.UIScreen
import platform.UIKit.UITraitCollection
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIView
import platform.UIKit.UIViewContentMode
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

internal class ComposeContainerView(
    private val useOpaqueConfiguration: Boolean,
    private val transparentForTouches: Boolean,
): CMPContainerView(frame = UIScreen.mainScreen.bounds) {
    init {
        setClipsToBounds(true)
        setOpaque(useOpaqueConfiguration)
        updateBackgroundColor()
    }

    private var metalView: MetalViewHolder? = null
    private var onDidMoveToWindow: (UIWindow?) -> Unit = {}
    private var onWillMoveToWindow: (UIWindow?) -> Unit = {}
    private var onLayoutSubviews: () -> Unit = {}
    private var onTraitCollectionDidChange: () -> Unit = {}
    private var onDraw: (needsSynchronousDraw: Boolean) -> Unit = {}
    private var foregroundStateListener: SceneForegroundStateListener? = null
    private var lastWindowScene: WeakReference<UIWindowScene>? = null
    private var onIntrinsicContentSizeInvalidated: (() -> Unit)? = null
    var onSizeThatFits: (CValue<CGSize>) -> CValue<CGSize>? = { null }
    var onIntrinsicContentSize: () -> CValue<CGSize>? = { null }

    val redrawer: MetalRedrawer? get() = metalView?.redrawer
    val hasInvalidations: Boolean get() = redrawer?.hasInvalidations ?: false

    private var isDisplayRequested = false

    override fun canBecomeFirstResponder(): Boolean {
        return true
    }

    override fun sizeThatFits(size: CValue<CGSize>): CValue<CGSize> =
        onSizeThatFits(size) ?: super.sizeThatFits(size)

    /**
     * Exposes `super.sizeThatFits` so sizing interop logic can obtain UIKit's default fallback
     * without re-entering [onSizeThatFits].
     */
    fun superSizeThatFits(size: CValue<CGSize>): CValue<CGSize> {
        return super.sizeThatFits(size)
    }

    override fun intrinsicContentSize(): CValue<CGSize> =
        onIntrinsicContentSize() ?: super.intrinsicContentSize()

    override fun invalidateIntrinsicContentSize() {
        super.invalidateIntrinsicContentSize()
        onIntrinsicContentSizeInvalidated?.invoke()
    }

    override fun traitCollectionDidChange(previousTraitCollection: UITraitCollection?) {
        super.traitCollectionDidChange(previousTraitCollection)

        updateBackgroundColor()
        onTraitCollectionDidChange()
    }

    private fun updateBackgroundColor() {
        backgroundColor = if (useOpaqueConfiguration) {
            when (traitCollection.userInterfaceStyle) {
                UIUserInterfaceStyle.UIUserInterfaceStyleDark -> UIColor.blackColor
                UIUserInterfaceStyle.UIUserInterfaceStyleLight -> UIColor.whiteColor
                else -> UIColor.whiteColor
            }
        } else {
            UIColor.clearColor
        }
    }

    fun updateMetalView(
        metalView: MetalViewHolder?,
        onWillMoveToWindow: (UIWindow?) -> Unit = {},
        onDidMoveToWindow: (UIWindow?) -> Unit = {},
        onLayoutSubviews: () -> Unit = {},
        onTraitCollectionDidChange: () -> Unit = {},
        onDraw: (needsSynchronousDraw: Boolean) -> Unit = {},
    ) {
        this.metalView?.dispose()
        this.metalView?.view?.removeFromSuperview()
        this.metalView = metalView

        this.onWillMoveToWindow = onWillMoveToWindow
        this.onDidMoveToWindow = onDidMoveToWindow
        this.onLayoutSubviews = onLayoutSubviews
        this.onTraitCollectionDidChange = onTraitCollectionDidChange
        this.onDraw = onDraw

        metalView?.let {
            addSubview(metalView.view)
        }
        updateLayout()
        window?.let(onWillMoveToWindow)
        window?.let(onDidMoveToWindow)

        onTraitCollectionDidChange()

        updateLastWindowScene()

        foregroundStateListener?.dispose()
        if (metalView == null) {
            foregroundStateListener = null
        } else {
            val isHybrid = metalView.redrawer is HybridMetalRedrawer
            foregroundStateListener = SceneForegroundStateListener(getScene = {
                window?.windowScene ?: if (isHybrid) lastWindowScene?.get() else null
            }) { isSceneInForeground ->
                metalView.redrawer.setInBackground(!isSceneInForeground)
                if (!isSceneInForeground) {
                    metalView.redrawer.awaitRenderingCompletion()
                } else if (window != null && metalView.redrawer.needsRedraw) {
                    setNeedsDisplay()
                }
            }
            window?.let { currentWindow ->
                metalView.redrawer.setInBackground(resolveInBackground(currentWindow))
            }
        }
        updateRedrawerState()
    }

    override fun willMoveToWindow(newWindow: UIWindow?) {
        super.willMoveToWindow(newWindow)

        onWillMoveToWindow(newWindow)
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()

        updateLastWindowScene()
        onDidMoveToWindow(window)

        window?.let { currentWindow ->
            val inBackground = resolveInBackground(currentWindow)
            metalView?.redrawer?.setInBackground(inBackground)
            if (!inBackground && metalView?.redrawer?.needsRedraw == true) {
                setNeedsSynchronousDraw()
            }
        }

        updateRedrawerState()

        // To avoid a situation where a user decided to call [layoutIfNeeded] on the detached view
        // using a certain frame and it will be attached to the window later, so there is a chance
        // that [onLayoutSubviews] will not be called when a [window] is set.
        setNeedsLayout()
    }

    private fun updateLastWindowScene() {
        window?.windowScene?.let { scene ->
            lastWindowScene = WeakReference(scene)
        }
    }

    private fun resolveInBackground(window: UIWindow): Boolean =
        window.windowScene?.let { scene ->
            scene.activationState == UISceneActivationStateBackground ||
                scene.activationState == UISceneActivationStateUnattached
        } ?: false

    private var isAnimating: Boolean = false

    override fun layoutSubviews() {
        performWithoutAnimation {
            super.layoutSubviews()
        }

        onLayoutSubviews()
        updateLayout()
    }

    /**
     * Compose renders with Metal, so this view must not override `drawRect:`: for a view that does,
     * Core Animation allocates and clears a CPU backing store of the view's size before every call.
     * UIKit ignores [setNeedsDisplay] on a view without `drawRect:`, so mark the layer directly.
     * Core Animation then calls [displayLayer] at the same point of the transaction commit.
     */
    override fun setNeedsDisplay() {
        requestDisplay()
    }

    /**
     * Same as [setNeedsDisplay], but cheap to call repeatedly: the scene invalidates drawing many
     * times per frame, and each call of an Objective-C method (which [setNeedsDisplay] is, even
     * when called from Kotlin) has a noticeable cost.
     */
    private fun requestDisplay() {
        if (isDisplayRequested) return

        layer.setNeedsDisplay()
        // Core Animation ignores the request while the bounds of the layer are empty.
        isDisplayRequested = layer.needsDisplay()
    }

    override fun displayLayer(layer: CALayer) {
        // Reset before drawing, so that a request made while drawing reaches the layer.
        isDisplayRequested = false

        onDraw(needsSynchronousDraw)

        needsSynchronousDraw = false

        if (needsDisablePresentWithTransactionOnNextDraw) {
            needsDisablePresentWithTransactionOnNextDraw = false
            metalView?.redrawer?.isForcedToPresentWithTransactionEveryFrame = false
        }
    }

    override fun safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()

        setNeedsLayout()
    }

    private fun updateRedrawerState() {
        val redrawer = metalView?.redrawer ?: return
        if (
            foregroundStateListener?.isSceneInForeground == false ||
            (window == null && redrawer !is HybridMetalRedrawer)
        ) {
            redrawer.awaitRenderingCompletion()
        }
    }

    /**
     * Indicates that the view needs to be drawn synchronously with the next layout pass to avoid
     * flickering.
     */
    private var needsSynchronousDraw = true

    /**
     * Flag indicating whether the `presentWithTransaction` feature of the render pipeline
     * should be disabled for the next draw operation. It causes a resizing issues when disabling
     * this feature before the next draw operation.
     */
    private var needsDisablePresentWithTransactionOnNextDraw = false

    /**
     * Raise the flag to indicate that the view needs to be drawn synchronously with the next layout.
     */
    fun setNeedsSynchronousDraw() {
        needsSynchronousDraw = true
        setNeedsDisplay()
    }

    private fun updateLayout() {
        val metalView = metalView ?: return
        if (isAnimating) {
            val oldSize = metalView.view.frame.useContents { size.toDpSize() }
            val newSize = bounds.useContents { size.toDpSize() }
            val targetRect = CGRectMake(
                0.0,
                0.0,
                max(oldSize.width.value, newSize.width.value).toDouble(),
                max(oldSize.height.value, newSize.height.value).toDouble()
            )
            if (!CGRectEqualToRect(metalView.view.frame, targetRect)) {
                setNeedsSynchronousDraw()
                performWithoutAnimation {
                    metalView.view.setFrame(targetRect)
                }
            }
        } else {
            if (!CGRectEqualToRect(metalView.view.frame, bounds)) {
                setNeedsSynchronousDraw()
                performWithoutAnimation {
                    metalView.view.setFrame(bounds)
                }
            }
        }
    }

    fun animateCrossFadeTransition(scope: CoroutineScope): () -> Unit {
        val image = viewContentImage()
        val imageView = UIImageView(frame = bounds).also(::addSubview)
        imageView.image = image
        imageView.setContentMode(UIViewContentMode.UIViewContentModeScaleToFill)

        setClipsToBounds(false)

        scope.launch {
            try {
                awaitCancellation()
            } finally {
                setClipsToBounds(true)
                imageView.removeFromSuperview()
            }
        }

        return {
            imageView.alpha = 0.0
        }
    }

    fun animateSizeTransition(scope: CoroutineScope, animations: suspend () -> Unit) {
        val metalView = metalView ?: return
        isAnimating = true
        updateLayout()
        metalView.redrawer.isForcedToPresentWithTransactionEveryFrame = true
        scope.launch {
            try {
                animations()
            } finally {
                isAnimating = false
                updateLayout()
                metalView.view.layoutIfNeeded()
                needsDisablePresentWithTransactionOnNextDraw = true
                setNeedsSynchronousDraw()
            }
        }
    }

    override fun hitTest(point: CValue<CGPoint>, withEvent: UIEvent?): UIView? {
        return super.hitTest(point, withEvent).takeUnless { transparentForTouches && it == this }
    }

    private fun viewContentImage(): UIImage {
        val renderer = UIGraphicsImageRenderer(bounds = bounds)
        return renderer.imageWithActions {
            this.drawViewHierarchyInRect(bounds, false)
        }
    }

    fun <T : Any> setIntrinsicContentSizeInvalidationHandler(
        owner: T,
        handler: T.() -> Unit
    ) {
        val ownerRef = WeakReference(owner)
        onIntrinsicContentSizeInvalidated = {
            ownerRef.get()?.handler()
        }
    }

}
