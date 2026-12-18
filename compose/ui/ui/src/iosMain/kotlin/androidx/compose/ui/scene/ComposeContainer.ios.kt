/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.compose.ui.scene

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.graphics.SkiaCanvasHolder
import androidx.compose.ui.asComposeSystemTheme
import androidx.compose.ui.navigationevent.IosBackNavigationEventInput
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.platform.DefaultArchitectureComponentsOwner
import androidx.compose.ui.platform.FrameChoreographer
import androidx.compose.ui.platform.IosUiMediaScope
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowContext
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.uikit.ComposeContainerConfiguration
import androidx.compose.ui.uikit.PreferredSizeReportingStrategy
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.uikit.PlistSanityCheck
import androidx.compose.ui.uikit.density
import androidx.compose.ui.uikit.embedSubview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachReversed
import androidx.compose.ui.viewinterop.InteropSyncTransaction
import androidx.compose.ui.window.ComposeContainerLifecycleDelegate
import androidx.compose.ui.window.ComposeContainerView
import androidx.compose.ui.window.FocusedViewsList
import androidx.compose.ui.window.MetalView
import androidx.compose.ui.window.onDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.enableSavedStateHandles
import androidx.savedstate.SavedState
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import platform.UIKit.UIApplication
import platform.UIKit.UIResponder
import platform.UIKit.UIUserInterfaceLayoutDirection
import platform.UIKit.UIUserInterfaceLayoutDirection.UIUserInterfaceLayoutDirectionLeftToRight
import platform.UIKit.UIUserInterfaceLayoutDirection.UIUserInterfaceLayoutDirectionRightToLeft
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.objc.OBJC_ASSOCIATION_RETAIN
import platform.objc.objc_getAssociatedObject
import platform.objc.objc_setAssociatedObject

/**
 * The class represents a common part of Compose integration for all iOS containers.
 */
internal class ComposeContainer(
    private val configuration: ComposeContainerConfiguration,
    private val content: @Composable () -> Unit,
    private val lifecycleDelegate: ComposeContainerLifecycleDelegate,
) {
    // Register before any property initializer / scene setup below touches the Skiko backend, so
    // every iOS entry point (ComposeHostingView, ComposeHostingViewController) is covered.
    init {
        registerSkikoComposeImplementation()
    }

    val view = ComposeContainerView(
        transparentForTouches = false,
        useOpaqueConfiguration = configuration.opaque,
    )

    private var mediator: ComposeSceneMediator? = null

    var rootForTestListener: PlatformContext.RootForTestListener? = null
        set(value) {
            field = value
            mediator?.rootForTestListener = value
            layersHolder?.layersViewController?.withLayers { layers ->
                layers.forEach { it.rootForTestListener = value }
            }
        }

    private val sceneSizing = ComposeSceneSizing(
        view = view,
        measureSceneSize = { constraints -> mediator?.measureSceneSize(constraints) },
        usesIntrinsicContentSize =
            configuration.preferredSizeReportingStrategy == PreferredSizeReportingStrategy.IntrinsicContentSize,
    )
    private val windowContext = WindowContext()
    private var layersHolder: ComposeLayersHolder? = null

    private val layersBackdropBlurRadius: Dp
        get() = layersHolder?.layersViewController?.backdropBlurRadius ?: 0.dp

    private var drawnBackdropBlurRadius: Dp = 0.dp
    private var layoutDirection = getApplicationLayoutDirection()
        set(value) {
            field = value
            mediator?.layoutDirection = value
            navigationEventInput?.layoutDirection = value
        }
    private var sceneJob: Job = Job().also {
        // The initial state of the container considered as "not active".
        // The `initializeComposeScene` must be called to set the active `sceneJob`.
        it.cancel()
    }
    private val viewModelStore = ViewModelStore()
    private var savedState: SavedState? = null
    private var mediatorComponentsOwner: DefaultArchitectureComponentsOwner? = null
    private val architectureComponentsOwner: DefaultArchitectureComponentsOwner
        get() = mediatorComponentsOwner
            ?: error("ArchitectureComponentsOwner is not initialized yet.")

    private val mediaScope = IosUiMediaScope(windowContext.windowInfo)
    private var navigationEventInput: IosBackNavigationEventInput? = null
    private var layoutInvalidationHandler: LayoutInvalidationHandler? = null
    private val fontScaleProvider = FontScaleProvider(
        view = view,
        onFontScaleChanged = ::onFontScaleChanged,
    )
    val hasInteropViews: Boolean get() = mediator?.hasInteropViews ?: false

    private val focusedViewsList = FocusedViewsList()

    private val canvasHolder = SkiaCanvasHolder()

    val currentLifecycleState: Lifecycle.State get() =
        architectureComponentsOwner.lifecycle.currentState

    private var isAppearanceTransitionInProgress: Boolean? = null

    init {
        view.onSizeThatFits = sceneSizing::sizeThatFits
        view.onIntrinsicContentSize = sceneSizing::intrinsicContentSize

        if (configuration.enforceStrictPlistSanityCheck) {
            PlistSanityCheck.performIfNeeded()
        }
        lifecycleDelegate.runOnDeinit {
            disposeComposeScene()
            windowContext.dispose()
        }
    }

    fun nestedCoroutineScope(
        addedContext: CoroutineContext = EmptyCoroutineContext
    ): CoroutineScope {
        val activeContext = mediator?.coroutineContext ?: Dispatchers.Main
        return CoroutineScope(activeContext + addedContext + Job(parent = sceneJob))
    }

    fun prepareAndGetSizeTransitionAnimation(withProgress: suspend ((Float) -> Unit) -> Unit): suspend () -> Unit {
        return mediator?.prepareAndGetSizeTransitionAnimation(withProgress) ?: {}
    }

    fun hasInvalidations(): Boolean {
        return view.hasInvalidations || mediator?.hasInvalidations == true ||
            layersHolder?.layersViewController?.hasInvalidations == true ||
            focusedViewsList.hasScheduledTasks ||
            isAppearanceTransitionInProgress == true
    }

    private fun onLayoutSubviews(frameChoreographer: FrameChoreographer) {
        frameChoreographer.runNonReentrantOrDispatch(
            task = {
                windowContext.updateWindowContainerSize()

                mediator?.updateKeyboardOverlap()
                mediator?.requestMeasureAndLayout {
                    sceneSizing.onLayout()
                }
            },
            dispatchedTask = {
                layoutInvalidationHandler?.invalidateLayoutIfNeeded()
                frameChoreographer.requestFrame()
            }
        )
    }

    private fun onTraitCollectionDidChange() {
        fontScaleProvider.onTraitCollectionDidChange()
        layoutDirection = view.effectiveUserInterfaceLayoutDirection.asLayoutDirection()
    }

    private fun onDidMoveToWindow(window: UIWindow?) {
        navigationEventInput?.onDidMoveToWindow(window, view)
        mediaScope.onDidMoveToWindow(window)

        window ?: return

        layersHolder?.layersViewController?.containerWindow = view.window
        windowContext.window = window
        lifecycleDelegate.windowScene = window.windowScene
    }

    fun updateInterfaceOrientationState() = mediaScope.updateInterfaceOrientationState()

    fun sceneDidAppear() {
        if (isAppearanceTransitionInProgress == true) {
            isAppearanceTransitionInProgress = false
        }
        mediator?.sceneDidAppear()

        // Because the container view can change during the modal transition animation,
        // the gesture handlers and layers view are added back when the animation ends.
        navigationEventInput?.onDidMoveToWindow(view.window, view)

        layoutInvalidationHandler?.invalidateLayoutIfNeeded()
        view.setNeedsDisplay()
    }

    fun sceneWillDisappear() {
        mediator?.sceneWillDisappear()

        navigationEventInput?.onDidMoveToWindow(null, view)
    }

    fun updateUserInterfaceStyle(style: UIUserInterfaceStyle) = mediaScope.updateUserInterfaceStyle(style)

    fun initializeComposeScene() {
        if (isAppearanceTransitionInProgress == null) {
            isAppearanceTransitionInProgress = true
        }
        sceneJob = Job()
        val frameChoreographer = view.window
            ?.let(FrameChoreographer::choreographerForWindow)
            ?: error("No window found")

        val containerCoroutineContext =
            frameChoreographer.coroutineContext + sceneJob

        val layoutInvalidationHandler = LayoutInvalidationHandler(containerCoroutineContext) {
            view.setNeedsLayout()
            view.invalidateIntrinsicContentSize()
        }
        this.layoutInvalidationHandler = layoutInvalidationHandler

        val metalView = MetalView(
            retrieveInteropTransaction = {
                mediator?.retrieveInteropTransaction() ?: InteropSyncTransaction.Empty
            },
            useSeparateRenderThreadWhenPossible = configuration.parallelRendering,
            draw = { canvas ->
             canvasHolder.drawInto(canvas) {
                layoutInvalidationHandler.postponeLayoutInvalidationCalls {
                    val blurRadius = layersBackdropBlurRadius
                    drawnBackdropBlurRadius = blurRadius
                    mediator?.draw(this@drawInto)
                    blurBackdrop(blurRadius, view.density)
                }
              }
            }
        )
        metalView.canBeOpaque = configuration.opaque
        val holder = ComposeLayersHolder(
            useSeparateRenderThreadWhenPossible = configuration.parallelRendering,
            coroutineContext = containerCoroutineContext,
            view = view
        ).also {
            layersHolder = it
        }

        mediatorComponentsOwner = DefaultArchitectureComponentsOwner(
            savedState = savedState,
            viewModelStore = viewModelStore
        )
        architectureComponentsOwner.enableSavedStateHandles()
        lifecycleDelegate.onLifecycleStateUpdated = architectureComponentsOwner::setLifecycleState

        val backNavigationEventInput = IosBackNavigationEventInput(
            frameChoreographer = frameChoreographer,
            density = view.density,
            initialLayoutDirection = layoutDirection,
            getTopLeftOffsetInWindow = { IntOffset.Zero }, // full screen
            endEdgePanGestureBehavior = configuration.endEdgePanGestureBehavior
        ).also {
            navigationEventInput = it
        }

        mediator = ComposeSceneMediator(
            frameChoreographer = frameChoreographer,
            onFocusBehavior = configuration.onFocusBehavior,
            isClearFocusOnMouseDownEnabled = configuration.isClearFocusOnMouseDownEnabled,
            focusedViewsList = focusedViewsList,
            windowContext = windowContext,
            architectureComponentsOwner = architectureComponentsOwner,
            coroutineContext = containerCoroutineContext,
            composeSceneFactory = { context ->
                PlatformLayersComposeScene(
                    frameRecomposer = frameChoreographer.frameRecomposer,
                    density = Density(windowContext.screenScale, fontScaleProvider.fontScale),
                    layoutDirection = layoutDirection,
                    composeSceneContext = createComposeSceneContext(
                        frameChoreographer = frameChoreographer,
                        platformContext = context,
                        layersHolder = holder,
                        containerCoroutineContext = containerCoroutineContext
                    ),
                    invalidateLayout = {
                        layoutInvalidationHandler.invalidateLayoutIfNeeded()
                    },
                    invalidateDraw = {
                        view.setNeedsDisplay()
                    },
                )
            },
            navigationEventInput = backNavigationEventInput,
            mediaScope = mediaScope,
            schedulePendingInteropViewUpdates = view::setNeedsDisplay,
        ).also { mediator ->
            mediator.rootForTestListener = rootForTestListener
            view.embedSubview(mediator.backgroundView)
            view.updateMetalView(
                metalView = metalView,
                onDidMoveToWindow = ::onDidMoveToWindow,
                onLayoutSubviews = { onLayoutSubviews(frameChoreographer) },
                onTraitCollectionDidChange = ::onTraitCollectionDidChange,
                onDraw = { needsSynchronousDraw ->
                    metalView.redrawer.onDraw(
                        needsSynchronousDraw = needsSynchronousDraw,
                        needsDraw = mediator.needsComposeSceneDraw ||
                            layersBackdropBlurRadius != drawnBackdropBlurRadius,
                        retrievePendingViewUpdatesInteropTransaction =
                            mediator::retrievePendingViewUpdatesInteropTransaction,
                    )
                },
            )
            view.embedSubview(mediator.overlayView)

            layoutInvalidationHandler.invalidateLayoutIfNeeded()
            mediator.setContent(parentCompositionContext = view.findParentCompositionContext()) {
                ProvideContainerCompositionLocals(content)
            }
        }

        mediaScope.startObserving()

        architectureComponentsOwner.navigationEventDispatcher.addInput(backNavigationEventInput)
        lifecycleDelegate.windowScene = windowScene
        backNavigationEventInput.onDidMoveToWindow(view.window, view)
        onFocusConditionsChanged()
    }

    fun disposeComposeScene() {
        isAppearanceTransitionInProgress = null
        if (mediator == null) return

        // Store the current state in the local savedState property. It is used to
        // provide the saved state to the next Compose scene when the container re-enters
        // the window hierarchy.
        savedState = architectureComponentsOwner.saveState()

        sceneJob.cancel()

        view.updateMetalView(metalView = null)
        navigationEventInput?.let {
            it.onDidMoveToWindow(null, view)
            architectureComponentsOwner.navigationEventDispatcher.removeInput(it)
        }
        navigationEventInput = null

        mediator = null

        layersHolder = null

        mediaScope.stopObserving()
    }

    private fun createComposeSceneContext(
        frameChoreographer: FrameChoreographer,
        platformContext: PlatformContext,
        layersHolder: ComposeLayersHolder,
        containerCoroutineContext: CoroutineContext,
    ): ComposeSceneContext {
        return object : ComposeSceneContext {
            override val platformContext: PlatformContext = platformContext

            override fun createLayer(
                density: Density,
                layoutDirection: LayoutDirection,
                focusable: Boolean,
                consumePointerInputOutside: Boolean,
            ): ComposeSceneLayer {
                val layer = IosComposeSceneLayer(
                    frameChoreographer = frameChoreographer,
                    onClosed = {
                        frameChoreographer.runNonReentrantOrDispatch {
                            layersHolder.getLayersViewController().detach(it)
                            onFocusConditionsChanged()
                        }
                    },
                    createComposeSceneContext = {
                        createComposeSceneContext(
                            frameChoreographer = frameChoreographer,
                            platformContext = it,
                            layersHolder = layersHolder,
                            containerCoroutineContext = containerCoroutineContext
                        )
                    },
                    layersViewController = layersHolder.getLayersViewController(),
                    initialDensity = Density(
                        layersHolder.getLayersViewController().windowContext.screenScale,
                        fontScaleProvider.fontScale,
                    ),
                    initialLayoutDirection = layoutDirection,
                    configuration = configuration,
                    onFocusConditionsChanged = ::onFocusConditionsChanged,
                    focusedViewsList = if (focusable) focusedViewsList.childFocusedViewsList() else null,
                    consumePointerInputOutside = consumePointerInputOutside,
                    parentCoroutineContext = containerCoroutineContext,
                    ownerProvider = architectureComponentsOwner,
                    mediaScope = mediaScope,
                    invalidateLayout = { layersHolder.getLayersViewController().invalidateLayout() },
                    invalidateDraw = { layersHolder.getLayersViewController().invalidateDraw() },
                )

                layer.rootForTestListener = rootForTestListener
                frameChoreographer.runNonReentrantOrDispatch {
                    // Attaching a new layer may cause unwanted layout call for ComposeContainerView
                    // beside the default layout and rendering path.
                    layersHolder.getLayersViewController().attach(layer)
                    onFontScaleChanged(fontScaleProvider.fontScale)
                    onFocusConditionsChanged()
                }

                return layer
            }
        }
    }

    /**
     * Enables or disables accessibility for each layer, as well as the root mediator, taking into
     * account layer order and ability to overlay underlying content.
     */
    private fun onFocusConditionsChanged() {
        var isFocusEnabled = true
        layersHolder?.layersViewController?.withLayers {
            it.fastForEachReversed { layer ->
                layer.isFocusEnabled = isFocusEnabled
                isFocusEnabled = isFocusEnabled && !layer.focusable
            }
        }
        mediator?.isFocusEnabled = isFocusEnabled
    }

    private fun onFontScaleChanged(fontScale: Float) {
        mediator?.setComposeSceneFontScale(fontScale)
        layersHolder?.layersViewController?.withLayers {
            it.fastForEach { layer ->
                layer.setComposeSceneFontScale(fontScale)
            }
        }
    }

    private val containingViewController: UIViewController get() {
        var responder: UIResponder? = view
        while (responder != null) {
            if (responder is UIViewController) {
                return responder
            }
            responder = responder.nextResponder
        }
        error("Compose Container mut be located inside a UIViewController")
    }

    @Composable
    private fun ProvideContainerCompositionLocals(content: @Composable () -> Unit) =
        CompositionLocalProvider(
            LocalUIViewController provides containingViewController,
            @Suppress("DEPRECATION")
            LocalSystemTheme provides mediaScope.systemTheme.asComposeSystemTheme(),
            content = content
        )

    private val windowScene: UIWindowScene?
        get() = view.window?.windowScene
}

private fun getApplicationLayoutDirection() =
    when (UIApplication.sharedApplication().userInterfaceLayoutDirection) {
        UIUserInterfaceLayoutDirectionRightToLeft -> LayoutDirection.Rtl
        else -> LayoutDirection.Ltr
    }

private class ComposeLayersHolder(
    private val useSeparateRenderThreadWhenPossible: Boolean,
    private val coroutineContext: CoroutineContext,
    private val view: ComposeContainerView
) {
    var layersViewController: ComposeLayersViewController? = null
        private set

    fun getLayersViewController(): ComposeLayersViewController {
        return layersViewController ?: run {
            val layers = ComposeLayersViewController(
                useSeparateRenderThreadWhenPossible = useSeparateRenderThreadWhenPossible,
                coroutineContext = coroutineContext,
                hostingComposeView = view
            )
            layers.containerWindow = view.window
            layersViewController = layers
            layers
        }
    }
}

private fun UIUserInterfaceLayoutDirection.asLayoutDirection(): LayoutDirection = when (this) {
    UIUserInterfaceLayoutDirectionLeftToRight -> LayoutDirection.Ltr
    UIUserInterfaceLayoutDirectionRightToLeft -> LayoutDirection.Rtl
    else -> {
        println("ComposeContainer: unexpected UIUserInterfaceLayoutDirection=$this, falling back to Ltr")
        LayoutDirection.Ltr
    }
}

/**
 * Prevent cases where invalidate layout may be called during the rendering process,
 * which lead to another frame rendering during the same frame.
 */
internal class LayoutInvalidationHandler(
    coroutineContext: CoroutineContext,
    private var doInvalidateLayout: () -> Unit
) {
    private var invalidationPostponed = false
    private var hasInvalidations = false
    private val scope = CoroutineScope(coroutineContext)

    init {
        coroutineContext.job.invokeOnCompletion {
            doInvalidateLayout = {}
        }
    }

    fun invalidateLayoutIfNeeded() {
        if (invalidationPostponed) {
            hasInvalidations = true
            return
        }
        doInvalidateLayout()
        hasInvalidations = false
    }

    fun postponeLayoutInvalidationCalls(block: () -> Unit) {
        assert(!invalidationPostponed)
        invalidationPostponed = true
        try {
            block()
        } finally {
            invalidationPostponed = false
        }
        if (hasInvalidations) {
            scope.launch {
                invalidateLayoutIfNeeded()
            }
        }
    }
}

private val compositionContextAssociationKey: COpaquePointer = nativeHeap.alloc<IntVar>().ptr

internal var UIResponder.attachedCompositionContext: CompositionContext?
    get() = (objc_getAssociatedObject(this, compositionContextAssociationKey)
        as? WeakReference<*>)?.get() as? CompositionContext
    set(value) {
        objc_setAssociatedObject(
            this,
            compositionContextAssociationKey,
            // Weak: a strongly retained context is a K/N GC root that leaks the hosting composition
            value?.let { WeakReference(it) },
            OBJC_ASSOCIATION_RETAIN
        )
    }

internal fun UIResponder.findParentCompositionContext(): CompositionContext {
    if (this is UIWindow) {
        return FrameChoreographer.choreographerForWindow(this)
            .frameRecomposer.compositionContext
    }
    this.attachedCompositionContext?.let {
        return it
    }
    return nextResponder?.findParentCompositionContext()
        ?: error("Unable to find parent composition context")
}
