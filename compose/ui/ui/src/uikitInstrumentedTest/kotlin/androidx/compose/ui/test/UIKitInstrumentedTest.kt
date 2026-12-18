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

package androidx.compose.ui.test

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.test.utils.activeHoverEvents
import androidx.compose.test.utils.activePinchEvents
import androidx.compose.test.utils.activePresses
import androidx.compose.test.utils.activeScrollEvents
import androidx.compose.test.utils.activeTouches
import androidx.compose.ui.platform.AccessibilityNotification
import androidx.compose.ui.platform.FrameChoreographer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformRootForTest
import androidx.compose.ui.scene.ComposeHostingView
import androidx.compose.ui.scene.ComposeHostingViewController
import androidx.compose.ui.scene.ComposeLayersViewController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.utils.TestHandle
import androidx.compose.ui.test.utils.beginKeyPress
import androidx.compose.ui.test.utils.beginModifierKeyPress
import androidx.compose.ui.test.utils.beginPress
import androidx.compose.ui.test.utils.center
import androidx.compose.ui.test.utils.dragSelectionHandleImpl
import androidx.compose.ui.test.utils.endPinch
import androidx.compose.ui.test.utils.endScroll
import androidx.compose.ui.test.utils.findFirstDescendant
import androidx.compose.ui.test.utils.getTouchesEvent
import androidx.compose.ui.test.utils.hold
import androidx.compose.ui.test.utils.isLoupeView
import androidx.compose.ui.test.utils.leftCenter
import androidx.compose.ui.test.utils.mouseDown
import androidx.compose.ui.test.utils.moveToLocationOnWindow
import androidx.compose.ui.test.utils.offsetBy
import androidx.compose.ui.test.utils.pinchBy
import androidx.compose.ui.test.utils.pinchEventAt
import androidx.compose.ui.test.utils.release
import androidx.compose.ui.test.utils.resetAllGestures
import androidx.compose.ui.test.utils.rightCenter
import androidx.compose.ui.test.utils.scrollBy
import androidx.compose.ui.test.utils.scrollEventAt
import androidx.compose.ui.test.utils.toCGPoint
import androidx.compose.ui.test.utils.touchDown
import androidx.compose.ui.test.utils.up
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.uikit.ComposeContainerConfiguration
import androidx.compose.ui.uikit.ComposeUIViewConfiguration
import androidx.compose.ui.uikit.ComposeUIViewControllerConfiguration
import androidx.compose.ui.uikit.embedSubview
import androidx.compose.ui.uikit.utils.CMPUIWindowSceneUtils
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.size
import androidx.compose.ui.unit.toDpOffset
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.window.KeyboardVisibilityListener
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.test.assertNotNull
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSDate
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSRunLoop
import platform.Foundation.NSSelectorFromString
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDelegateProtocol
import platform.UIKit.UIColor
import platform.UIKit.UIContentSizeCategory
import platform.UIKit.UIDevice
import platform.UIKit.UIEvent
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIInterfaceOrientation
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationMask
import platform.UIKit.UIInterfaceOrientationMaskAll
import platform.UIKit.UIInterfaceOrientationMaskLandscapeLeft
import platform.UIKit.UIInterfaceOrientationMaskLandscapeRight
import platform.UIKit.UIInterfaceOrientationMaskPortrait
import platform.UIKit.UIInterfaceOrientationMaskPortraitUpsideDown
import platform.UIKit.UIInterfaceOrientationPortrait
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown
import platform.UIKit.UIKeyModifierFlags
import platform.UIKit.UIPressType
import platform.UIKit.UIPressesEvent
import platform.UIKit.UIScreen
import platform.UIKit.UITextInputProtocol
import platform.UIKit.UITouch
import platform.UIKit.UITraitCollection
import platform.UIKit.UITraitEnvironmentLayoutDirection
import platform.UIKit.UITraitEnvironmentLayoutDirectionLeftToRight
import platform.UIKit.UIUserInterfaceIdiomPad
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowDidBecomeVisibleNotification
import platform.UIKit.UIWindowScene
import platform.UIKit.endEditing
import platform.UIKit.setOverrideTraitCollection
import platform.UIKit.systemBackgroundColor
import platform.UIKit.traitOverrides
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Sets up the test environment for iOS instrumented tests, runs the given [test][testBlock] against
 * UIView- and UIViewController-based Compose Container.
 * Then tears down the test environment.
 * Use the methods on [UIKitInstrumentedTest] in the test to find compose content and make
 * assertions on it.
 * @param [testBlock] The test function.
 */
internal fun runUIKitInstrumentedTest(testBlock: UIKitInstrumentedTest.() -> Unit) {
    runUIKitInstrumentedTest(useHostingView = true, testBlock)
    runUIKitInstrumentedTest(useHostingView = false, testBlock)
}

internal fun runUIKitInstrumentedTest(useHostingView: Boolean, testBlock: UIKitInstrumentedTest.() -> Unit) {
    println("Debug: Running test with ${if (useHostingView) "ComposeHostingView" else "ComposeHostingViewController"}")
    with(UIKitInstrumentedTest(useHostingView = useHostingView)) {
        try {
            testBlock()
        } finally {
            tearDown()
        }
    }
}

/**
 * Sets up the test environment for iOS instrumented tests, runs the given [test][testBlock] against
 * UIView- and UIViewController-based Compose Container, passing provided parameters to each test.
 * Then tears down the test environment.
 * Use the methods on [UIKitInstrumentedTest] in the test to find compose content and make
 * assertions on it.
 * @param [ignoreIf] Condition to ignore the test.
 * @param [ignoreNotes] A description of why the test is ignored if it doesn't run.
 * @param [params] The parameters to configure the test run.
 * @param [testBlock] The test function.
 */
internal fun <T> runUIKitInstrumentedTest(
    ignoreIf: Boolean = false,
    ignoreNotes: String = "",
    params: List<T>,
    testBlock: UIKitInstrumentedTest.(T) -> Unit
) {
    if (ignoreIf) {
        println("Debug: Ignored test: $ignoreNotes")
        return
    }

    for (param in params) {
        runUIKitInstrumentedTest(testBlock = { testBlock(param) })
    }
}

/**
 * Sets up the test environment for iOS instrumented tests, runs the given [test][testBlock]
 * and then tears down the test environment. Use the methods on [UIKitInstrumentedTest]
 * in the test to find compose content and make assertions on it.
 * @param [ignoreIf] Condition to ignore the test.
 * @param [ignoreNotes] A description of why the test is ignored if it doesn't run.
 * @param [testBlock] The test function.
 */
internal fun runUIKitInstrumentedTest(
    ignoreIf: Boolean,
    ignoreNotes: String,
    testBlock: UIKitInstrumentedTest.() -> Unit
) {
    if (ignoreIf) {
        println("Debug: Ignored test: $ignoreNotes")
        return
    }
    runUIKitInstrumentedTest(testBlock = testBlock)
}

/**
 * Remembers a bottom-sheet state and a focus requester, then requests focus once the sheet is expanded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberFocusedBottomSheetState(): Pair<FocusRequester, SheetState> {
    val focusRequester = remember { FocusRequester() }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.currentValue }
            .first { it == SheetValue.Expanded }
        focusRequester.requestFocus()
    }
    return focusRequester to sheetState
}

/**
 * A class designed for instrumented testing of UIKit-related functionality. It provides methods for setting
 * content, simulating user interactions, and managing application lifecycle during testing scenarios.
 *
 * This class is primarily intended for internal use within a Compose multiplatform environment that integrates
 * with UIKit APIs on iOS.
 *
 * Constructor properties are initialized with the attributes of the main screen and a mock delegate to simulate
 * the application setup.
 */
@OptIn(ExperimentalForeignApi::class)
internal class UIKitInstrumentedTest(
    val useHostingView: Boolean
) {
    @Suppress("ConstPropertyName")
    companion object {
        /**
         * The factor by which animations are sped up in instrumented tests.
         */
        internal const val TestsAnimationSpeed = 100f

        /**
         * Increased animation speed for tests that checks animation, but no constraints to have it
         * real one-to-one speed.
         */
        internal const val IncreasedAnimationSpeed = 2f

        /**
         * Real animation speed for tests that require one-to-one animations.
         */
        internal const val RealAnimationSpeed = 1f

        /**
         * The default duration of drag gestures in instrumented tests.
         */
        internal val DefaultDragDuration = 0.05.seconds

        /**
         * The default duration of swipe gestures in instrumented tests.
         */
        internal val DefaultSwipeDuration = 0.05.seconds

        /**
         * The default duration of edge gestures in instrumented tests.
         */
        internal val DefaultEdgeGestureDuration = 0.05.seconds

        /**
         * The maximum distance a touch moves within a single touch event during drag gestures.
         *
         * UIKit gesture recognizers (e.g. edge pan and navigation swipe back) fail to recognize
         * a gesture when a touch jumps too far between events
         */
        internal val MaxDragStep = 20.dp

        /**
         * The maximum time given to UIKit to apply a requested interface orientation change.
         *
         * The orientation change is driven by the system rather than by the window's layer, so this
         * duration doesn't scale with [animationSpeed].
         */
        internal val InterfaceOrientationChangeDuration = 500.milliseconds

        fun delay(timeoutMillis: Long) = delay(timeoutMillis.milliseconds)

        fun delay(duration: Duration) {
            val runLoop = NSRunLoop.currentRunLoop()
            runLoop.runUntilDate(
                NSDate.dateWithTimeIntervalSinceNow(duration.toDouble(DurationUnit.SECONDS))
            )
        }

        fun waitUntil(
            conditionDescription: String? = null,
            timeoutMillis: Long = 5_000,
            condition: () -> Boolean
        ) {
            val runLoop = NSRunLoop.currentRunLoop()
            val endTime = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
            runLoop.runUntilDate(NSDate())
            while (!condition()) {
                if (TimeSource.Monotonic.markNow() > endTime) {
                    throw AssertionError(conditionDescription ?: "Timeout ${timeoutMillis}ms reached.")
                }
                runLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.005))
            }
        }

        /**
         * Waits for [condition] like [waitUntil], but a timeout does not fail the test:
         * returns whether the condition became true.
         */
        fun waitFor(
            timeoutMillis: Long = 5_000,
            condition: () -> Boolean
        ): Boolean {
            val runLoop = NSRunLoop.currentRunLoop()
            val endTime = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
            runLoop.runUntilDate(NSDate())
            while (!condition()) {
                if (TimeSource.Monotonic.markNow() > endTime) return false
                runLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.005))
            }
            return true
        }

        val iPadOrientationChangesNotSupported: Boolean get() =
            !(available(OS.Ios to OSVersion(16)) && isRunningOnIPad)

        val isRunningOnIPad: Boolean get() = UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad
    }

    internal val rootForTestRegistry = RootForTestRegistry()

    private val screen = UIScreen.mainScreen()
    val density = Density(density = screen.scale.toFloat())
    val appDelegate = MockAppDelegate()
    var animationSpeed: Float by appDelegate::animationSpeed

    val keyboardHeight: Dp get() =
        KeyboardVisibilityListener.keyboardFrame.useContents { size.height.dp }
    val screenBounds: DpRect get() = screen.bounds().toDpRect()
    val screenSize: DpSize get() = screenBounds.size
    val safeDrawingRect: DpRect get() = screenBounds.let { rect ->
        viewController.view.safeAreaInsets.useContents {
            DpRect(
                left = rect.left + Dp(this.left.toFloat()),
                top = rect.top + Dp(this.top.toFloat()),
                right = rect.right - Dp(this.right.toFloat()),
                bottom = rect.bottom - Dp(this.bottom.toFloat()),
            )
        }
    }
    val accessibilityNotifications = mutableListOf<AccessibilityNotification>()
    val lastAccessibilityNotification: AccessibilityNotification?
        get() = accessibilityNotifications.lastOrNull()
    private var hostingViewController: ComposeHostingViewController? = null
    private var hostingView: ComposeHostingView? = null

    val viewController: UIViewController get() = awaitViewController()

    private val attachedViewController: UIViewController?
        get() = appDelegate.window?.rootViewController

    private fun awaitViewController(): UIViewController {
        val rootViewController = attachedViewController
        if (rootViewController != null) { return rootViewController }

        waitUntil(
            conditionDescription = "viewController: timeout waiting for the root view controller.",
        ) { attachedViewController != null }

        return checkNotNull(attachedViewController)
    }

    val frameChoreographer: FrameChoreographer? get() =
        appDelegate.window()?.let { FrameChoreographer.choreographerForWindow(it) }

    fun setContent(
        configure: ComposeContainerConfiguration.() -> Unit = {},
        interfaceOrientation: UIInterfaceOrientation = UIInterfaceOrientationPortrait,
        layoutDirection: UITraitEnvironmentLayoutDirection = UITraitEnvironmentLayoutDirectionLeftToRight,
        content: @Composable () -> Unit
    ) = setupWindow(
        interfaceOrientation = interfaceOrientation,
        rootViewController = {
            createViewControllerHostingCompose(configure, content).also {
                it.setLayoutDirection(layoutDirection)
            }
        }
    )

    /**
     * Installs [rootViewController] into the test window and waits until the Compose scene owned by
     * this [UIKitInstrumentedTest] is idle.
     *
     * Use this when a test needs a custom UIKit hierarchy around Compose, for example a navigation
     * controller or a view controller presented by UIKit.
     */
    fun setupWindow(
        interfaceOrientation: UIInterfaceOrientation = UIInterfaceOrientationPortrait,
        rootViewController: () -> UIViewController,
    ) {
        accessibilityNotifications.clear()
        AccessibilityNotification.onNotificationPostedForTests = {
            accessibilityNotifications.add(it)
        }

        appDelegate.setUpWindow(rootViewController())

        waitForIdle()

        rotateTo(interfaceOrientation)
    }

    /**
     * Rotates the test window to [interfaceOrientation] and waits until the rotation transition and
     * the layout it triggers are finished.
     */
    fun rotateTo(interfaceOrientation: UIInterfaceOrientation) {
        if (appDelegate.requestInterfaceOrientationChangeIfNeeded(interfaceOrientation)) {
            val window = checkNotNull(appDelegate.window)
            fun isOrientationApplied() =
                window.windowScene?.interfaceOrientation == interfaceOrientation &&
                    window.bounds.useContents { size.width > size.height } ==
                    interfaceOrientation.isLandscape

            // The device may not support the requested orientation (e.g. portrait upside down on
            // iPhones with Face ID), so stop waiting after [InterfaceOrientationChangeDuration].
            val endTime = TimeSource.Monotonic.markNow() + InterfaceOrientationChangeDuration
            while (!isOrientationApplied() && TimeSource.Monotonic.markNow() < endTime) {
                delay(5)
            }
            waitForIdle()
        }
    }

    /**
     * Creates a [UIViewController] that hosts [content] using the container variant selected by
     * [useHostingView].
     */
    fun createViewControllerHostingCompose(
        configure: ComposeContainerConfiguration.() -> Unit = {},
        content: @Composable () -> Unit
    ): UIViewController = if (useHostingView) {
        UIViewController().also {
            it.view.embedSubview(createComposeHostingView(configure, content))
        }
    } else {
        createComposeHostingViewController(configure, content)
    }

    /**
     * Creates a [ComposeHostingView] for [content] and records it as the active Compose container
     * for idleness and redrawer checks.
     */
    fun createComposeHostingView(
        configure: ComposeUIViewConfiguration.() -> Unit = {},
        content: @Composable () -> Unit
    ): ComposeHostingView {
        val configuration = ComposeUIViewConfiguration()
            .apply { enforceStrictPlistSanityCheck = false }
            .apply(configure)

        return ComposeHostingView(
            configuration = configuration,
            content = content,
        ).also {
            it.rootForTestListener = rootForTestRegistry
            this.hostingView = it
        }
    }

    /**
     * Creates a [ComposeHostingViewController] for [content] and records it as the active Compose
     * container for idleness and redrawer checks.
     */
    fun createComposeHostingViewController(
        configure: ComposeUIViewControllerConfiguration.() -> Unit = {},
        content: @Composable () -> Unit
    ): ComposeHostingViewController {
        val configuration = ComposeUIViewControllerConfiguration()
            .apply { enforceStrictPlistSanityCheck = false }
            .apply(configure)

        return ComposeHostingViewController(
            configuration = configuration,
            content = content,
        ).also {
            it.rootForTestListener = rootForTestRegistry
            this.hostingViewController = it
        }
    }

    fun tearDown() {
        clearComposeContainerReferencesIfDetached()

        // A test must finish every artificial gesture it started: a session that is never
        // completed is only dropped from the holders by the cleanup below, without the
        // gesture end ever being delivered. Capture the unfinished sessions before the
        // cleanup drops them, and fail the test only after the cleanup restored the
        // environment for the next one — a failure must not leak sessions further.
        val unfinishedTouches = UITouch.activeTouches()
        val unfinishedScrollEvents = UIEvent.activeScrollEvents()
        val unfinishedPinchEvents = UIEvent.activePinchEvents()
        val unfinishedHoverEvents = UIEvent.activeHoverEvents()
        val unfinishedPresses = UIPressesEvent.activePresses()

        // Stop text editing and hide keyboard if any
        attachedViewController?.view?.endEditing(force = true)
        try {
            waitForIdle()
            if (attachedViewController != null) {
                // The loupe is hosted by a window that outlives the test, so it must be hidden
                // before the next test starts looking for it.
                waitUntil("Selection loupe should hide before the next test") {
                    findFirstDescendant { it.isLoupeView } == null
                }
            }
        } finally {
            AccessibilityNotification.onNotificationPostedForTests = null
            appDelegate.cleanUp()
        }

        val unfinishedGestures = buildList {
            if (unfinishedTouches.isNotEmpty()) add("${unfinishedTouches.size} touch(es)")
            if (unfinishedScrollEvents.isNotEmpty()) add("${unfinishedScrollEvents.size} scroll/pan session(s)")
            if (unfinishedPinchEvents.isNotEmpty()) add("${unfinishedPinchEvents.size} pinch/zoom session(s)")
            if (unfinishedHoverEvents.isNotEmpty()) add("${unfinishedHoverEvents.size} hover session(s)")
            if (unfinishedPresses.isNotEmpty()) add("${unfinishedPresses.size} key press(es)")
        }
        if (unfinishedGestures.isNotEmpty()) {
            fail("Test finished with unfinished artificial gesture(s): " + unfinishedGestures.joinToString())
        }
    }

    fun stopComposeScene() {
        hostingView?.viewDidLeaveWindowHierarchy()
        hostingViewController?.viewControllerDidLeaveWindowHierarchy()
    }

    private fun clearComposeContainerReferencesIfDetached() {
        if (hostingView != null && hostingView?.window == null) {
            hostingView = null
        }
        if (hostingViewController != null && hostingViewController?.view?.window == null) {
            hostingViewController = null
        }
    }

    private val isIdle: Boolean
        get() {
            val hadSnapshotChanges = Snapshot.current.hasPendingChanges()
            val isApplyObserverNotificationPending = Snapshot.isApplyObserverNotificationPending
            val containerInvalidations =
                hostingViewController?.hasInvalidations() ?: hostingView?.hasInvalidations()
                ?: false
            return !hadSnapshotChanges && !isApplyObserverNotificationPending && !containerInvalidations
        }

    fun waitForIdle(timeoutMillis: Long = 5_000) {
        waitUntil(
            conditionDescription = "waitForIdle: timeout ${timeoutMillis}ms reached.",
            timeoutMillis = timeoutMillis
        ) {
            clearComposeContainerReferencesIfDetached()
            // Apply pending UIKit layout, e.g., after interop view frame changes. It may update
            // Compose state (insets, sizes) and schedule more work.
            appDelegate.window?.layoutIfNeeded()
            isIdle
        }
    }

    fun delay(timeoutMillis: Long) = UIKitInstrumentedTest.delay(timeoutMillis)

    fun delay(duration: Duration) = UIKitInstrumentedTest.delay(duration)

    fun waitUntil(
        conditionDescription: String? = null,
        timeoutMillis: Long = 5_000,
        condition: () -> Boolean
    ) = UIKitInstrumentedTest.waitUntil(conditionDescription, timeoutMillis, condition)

    fun waitFor(
        timeoutMillis: Long = 5_000,
        condition: () -> Boolean
    ) = UIKitInstrumentedTest.waitFor(timeoutMillis, condition)

    fun setLayoutDirection(layoutDirection: UITraitEnvironmentLayoutDirection) =
        viewController.setLayoutDirection(layoutDirection)

    // Touches:

    /**
     * Simulates a touch-down event at the specified position on the screen.
     *
     * @param position The position on the window.
     * @param window will be used to handle touches; otherwise,
     * the window hosting the view will be used.
     * @param fromEdge If true, the touch will be simulated from the edge of the screen.
     * @return A UITouch object representing the touch interaction.
     */
    fun touchDown(position: DpOffset, window: UIWindow? = null, fromEdge: Boolean = false): UITouch {
        return getTargetWindow(position, window).touchDown(position, fromEdge)
    }

    fun dragFromLeftEdge(
        duration: Duration = DefaultEdgeGestureDuration,
    ): UITouch {
        val fromPosition = screenBounds.leftCenter()
        val toPosition = screenBounds.rightCenter().offsetBy(dx = (-16).dp)

        return touchDown(fromPosition, fromEdge = true)
            .dragTo(toPosition, duration = duration)
    }

    fun dragFromRightEdge(
        duration: Duration = DefaultEdgeGestureDuration,
    ): UITouch {
        val fromPosition = screenBounds.rightCenter().offsetBy(dx = (-1).dp)
        val toPosition = screenBounds.leftCenter().offsetBy(dx = 16.dp)

        return touchDown(fromPosition, fromEdge = true)
            .dragTo(toPosition, duration = duration)
    }

    fun swipeFromLeftEdge() = dragFromLeftEdge().up()

    fun swipeFromRightEdge() = dragFromRightEdge().up()

    /**
     * Simulates a mouse-down event at the specified position on the screen.
     *
     * @param position The position on the window.
     * @param window will be used to handle mouse/trackpad click; otherwise,
     * the window hosting the view will be used.
     * @return A UITouch object representing the mouse/trackpad interaction.
     */
    fun mouseDown(position: DpOffset, window: UIWindow? = null): UITouch {
        return getTargetWindow(position, window).mouseDown(position)
    }

    private fun getTargetWindow(position: DpOffset, window: UIWindow? = null): UIWindow {
        return window ?: appDelegate.window()!!
            .windowScene!!
            .windows
            .findLast {
                it as UIWindow
                it.hitTest(position.toCGPoint(), it.getTouchesEvent()) != null
            } as UIWindow
    }

    /**
     * Simulates a button press and release for [pressType].
     *
     * @param pressType buttons that a person can press.
     */
    fun keystroke(pressType: UIPressType) {
        val window = appDelegate.window() ?: error("No active window in MockAppDelegate")
        return window.beginPress(pressType).release()
    }

    /**
     * Simulates a hardware-keyboard press and release for [char].
     *
     * @param char character to be typed.
     */
    fun keystroke(char: Char) {
        val window = appDelegate.window() ?: error("No active window in MockAppDelegate")
        return window.beginKeyPress(char).release()
    }

    /**
     * Simulates a hardware-keyboard shortcut press and release for [char] combined with
     * the given [modifierFlags] (e.g. `UIKeyModifierCommand` for ⌘-shortcuts).
     */
    fun keystroke(char: Char, modifierFlags: UIKeyModifierFlags) {
        val window = appDelegate.window() ?: error("No active window in MockAppDelegate")
        return window.beginKeyPress(char, modifierFlags).release()
    }

    /**
     * Simulates pressing a character key on the hardware keyboard and returns the
     * in-flight [UIPressesEvent] so the caller can release it later.
     *
     * @param char The character to press.
     * @param modifierFlags The modifier keys held while pressing [char] (e.g. `UIKeyModifierShift`).
     *   Defaults to no modifiers.
     */
    fun beginKeyPress(char: Char, modifierFlags: UIKeyModifierFlags = 0): UIPressesEvent {
        val window = appDelegate.window() ?: error("No active window in MockAppDelegate")
        return window.beginKeyPress(char, modifierFlags)
    }

    /**
     * Simulates pressing a single modifier key (Shift, Cmd, Alt, Control) down and returns the
     * in-flight [UIPressesEvent] so the caller can release it later.
     *
     * @param newModifierFlags A new [UIKeyModifierFlags] that will be added to previous modifiers.
     * @param currentModifiers The accumulated modifier state before this key is applied.
     *   Defaults to no flags.
     */
    fun beginModifierKeyPress(
        newModifierFlags: UIKeyModifierFlags,
        currentModifiers: UIKeyModifierFlags = 0,
    ): UIPressesEvent {
        val window = appDelegate.window() ?: error("No active window in MockAppDelegate")
        return window.beginModifierKeyPress(newModifierFlags, currentModifiers)
    }

    /**
     * Type text using [keystroke] events
     *
     * @param text to type on keyboard
     */
    fun typeWithKeyboard(text: String) {
        text.forEach(::keystroke)
        waitForIdle()
    }

    /**
     * Simulates a tap gesture at the specified position on the screen.
     *
     * @param position The position on the root hosting controller.
     */
    fun tap(position: DpOffset) {
        return touchDown(position).up()
    }

    /**
     * Simulates a click gesture at the specified position on the screen.
     *
     * @param position The position on the root hosting controller.
     */
    fun click(position: DpOffset) {
        return mouseDown(position).up()
    }

    /**
     * Simulates a tap gesture for a given AccessibilityTestNode.
     */
    fun AccessibilityTestNode.tap() {
        val frame = frame ?: error("Internal error. Frame is missing.")
        return tap(frame.center())
    }

    /**
     * Simulates a long press gesture for a given AccessibilityTestNode.
     */
    fun AccessibilityTestNode.longPress(duration: Duration = 0.5.seconds) {
        val frame = frame ?: error("Internal error. Frame is missing.")
        val touch = touchDown(frame.center())
        touch.hold()
        Companion.delay(duration.inWholeMilliseconds)
        touch.up()
    }

    /**
     * Simulates a trackpad click gesture for a given AccessibilityTestNode.
     */
    fun AccessibilityTestNode.click() {
        val frame = frame ?: error("Internal error. Frame is missing.")
        return click(frame.center())
    }

    fun AccessibilityTestNode.doubleTap() {
        val frame = frame ?: error("Internal error. Frame is missing.")
        tap(frame.center())
        delay(50)
        return tap(frame.center())
    }

    fun AccessibilityTestNode.warmUpMultiTap() {
        tap(pointInNode(xFraction = 0.9f, yFraction = 0.5f))
        waitForIdle()
    }

    /**
     * Simulates a touch-down event at the center of a given AccessibilityTestNode.
     */
    fun AccessibilityTestNode.touchDown(useNodeWindow: Boolean = false): UITouch {
        val frame = frame ?: error("Internal error. Frame is missing.")
        val window = (element as? UIView)?.window?.takeIf { useNodeWindow }
        return touchDown(frame.center(), window)
    }

    fun AccessibilityTestNode.longPressAndReleaseAfterLoupe() {
        val touch = touchDown()
        waitUntil("Selection loupe should appear after long press") {
            findFirstDescendant { it.isLoupeView } != null
        }
        touch.up()
    }

    fun AccessibilityTestNode.openToolbarForLeadingWord(
        manualDoubleTapIntervalDelay: Long
    ) {
        tap()
        val tapPoint = pointInNode(xFraction = 0.1f, yFraction = 0.5f)
        tap(tapPoint)
        delay(manualDoubleTapIntervalDelay)
        tap(tapPoint)
        waitForContextMenu()
    }

    fun AccessibilityTestNode.pointInNode(
        xFraction: Float,
        yFraction: Float,
    ): DpOffset {
        val frame = frame!!
        return DpOffset(
            x = frame.left + (frame.right - frame.left) * xFraction,
            y = frame.top + (frame.bottom - frame.top) * yFraction,
        )
    }

    /**
     * The semantics node this accessibility node was built from, located by its test tag.
     */
    val AccessibilityTestNode.semanticsNode: SemanticsNode
        get() = findSemanticsNode(
            identifier ?: error("Accessibility node \"$label\" has no testTag to be found by.")
        )

    /**
     * The window-space point (in Dp) of the caret for character [offset] in this text node. Use it
     * to aim touch gestures at a specific character.
     *
     * Caveat — a tap on an iOS field (including the focus-gaining tap) does not leave the caret
     * mid-word: it snaps to a word boundary, so this point is an aim, not a guaranteed landing offset.
     * On the Compose path the snap splits at the word's midpoint (first half → word start, second half
     * → word end; see `determineCursorDesiredOffset`). The native UITextInput path follows the same
     * idea, but its split point is private to iOS and varies with word length, font and more; treat it
     * as the Compose path, yet only clearly-leading and clearly-trailing taps are deterministic — a tap
     * in the start-to-middle zone may snap either way.
     */
    fun AccessibilityTestNode.characterPosition(offset: Int): DpOffset {
        val node = semanticsNode
        val results = mutableListOf<TextLayoutResult>()
        val _ = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val layout = results.firstOrNull()
            ?: error("Node with testTag \"$identifier\" has no GetTextLayoutResult action (not a text field?).")
        val caret = layout.getCursorRect(offset)
        val origin = node.positionInWindow
        return with(density) {
            DpOffset(
                (origin.x + caret.center.x).toDp(),
                (origin.y + caret.center.y).toDp(),
            )
        }
    }

    fun AccessibilityTestNode.tapCharacter(offset: Int) {
        tap(characterPosition(offset))
    }

    fun AccessibilityTestNode.longPressCharacter(offset: Int) {
        val touch = touchDown(characterPosition(offset))
        waitUntil("Selection loupe should appear after long press") {
            findFirstDescendant { it.isLoupeView } != null
        }
        touch.up()
    }

    /** Taps character [offset] in this text node [count] times in a row: 2 = double tap, 3 = triple. */
    fun AccessibilityTestNode.multiTapCharacter(offset: Int, count: Int) {
        require(count >= 1) { "count must be >= 1, was $count" }
        val point = characterPosition(offset)
        repeat(count) { i ->
            if (i > 0) delay(50)
            tap(point)
        }
    }

    /**
     * Drags the [handle] of the selection in this text node until the edge it holds reaches
     * character [toOffset]. See [dragSelectionHandleImpl] for which offset the edge actually lands
     * on.
     */
    fun AccessibilityTestNode.dragSelectionHandle(
        handle: TestHandle,
        toOffset: Int,
        duration: Duration = DefaultDragDuration,
    ) = dragSelectionHandleImpl(this, handle, toOffset, duration)

    /**
     * Simulates a drag gesture on the screen, moving the touch from its current location to a specified position
     * over a given duration.
     *
     * @param location The target position of the drag in DpOffset.
     * @param duration The duration of the drag gesture, defaulting to [DefaultDragDuration].
     * @return The same UITouch instance after completing the drag gesture.
     */
    private fun UITouch.dragTo(location: DpOffset, duration: Duration = DefaultDragDuration): UITouch {
        val startLocation = locationInView(null).toDpOffset()

        val startTime = TimeSource.Monotonic.markNow()
        var currentTime = startTime
        var touchLocation = startLocation
        while (currentTime <= startTime + duration) {
            val progress = ((currentTime - startTime) / duration).coerceIn(0.0, 1.0)
            touchLocation = moveToLocationInSteps(touchLocation, lerp(startLocation, location, progress.toFloat()))
            NSRunLoop.currentRunLoop().runUntilDate(NSDate.dateWithTimeIntervalSinceNow(1.0 / 60))
            currentTime = TimeSource.Monotonic.markNow()
        }
        moveToLocationInSteps(touchLocation, location)
        return this
    }

    private fun UITouch.moveToLocationInSteps(from: DpOffset, to: DpOffset): DpOffset {
        val distance = hypot((to.x - from.x).value, (to.y - from.y).value)
        val steps = ceil(distance / MaxDragStep.value).toInt().coerceAtLeast(1)
        for (step in 1..steps) {
            val touchLocation = lerp(from, to, step.toFloat() / steps)
            this.moveToLocationOnWindow(touchLocation)
        }
        return to
    }

    /**
     * Simulates a drag gesture on the screen, moving the touch from its current location by a specified offset
     * over a given duration.
     *
     * @param offset The offset by which the touch is moved, specified as a DpOffset.
     * @param duration The duration of the drag gesture, defaulting to [DefaultDragDuration].
     * @return The same UITouch instance after completing the drag gesture.
     */
    fun UITouch.dragBy(offset: DpOffset, duration: Duration = DefaultDragDuration): UITouch {
        return dragTo(locationInView(null).toDpOffset() + offset, duration)
    }

    /**
     * Simulates a drag gesture on the screen, moving the touch from its current location by specified x and y offsets
     * over a given duration.
     *
     * @param dx The horizontal offset by which the touch is moved, specified as a Dp. Defaults to 0.dp.
     * @param dy The vertical offset by which the touch is moved, specified as a Dp. Defaults to 0.dp.
     * @param duration The duration of the drag gesture, specified as a Duration. Defaults to [DefaultDragDuration].
     * @return The same UITouch instance after completing the drag gesture.
     */
    fun UITouch.dragBy(dx: Dp = 0.dp, dy: Dp = 0.dp, duration: Duration = DefaultDragDuration): UITouch {
        return dragBy(DpOffset(dx, dy), duration)
    }

    /**
     * Simulates a trackpad continuous pan gesture as a stateful scroll session anchored
     * at [position].
     * All scroll synthesis goes through the `UIEvent (CMPScroll)` category in
     * `UIEvent+Test.m`, which dispatches via `-[UIApplication sendEvent:]` and
     * then forces each [UIPanGestureRecognizer] into the matching state so
     * target-actions observe the proper `Began → Changed …→ Ended` lifecycle.
     */
    fun trackpadPan(
        position: DpOffset,
        dx: Dp = 0.dp,
        dy: Dp = 0.dp,
        duration: Duration = 0.1.seconds,
        performFling: Boolean = false
    ) {
        val stepInterval = 16.milliseconds
        val steps = maxOf(1, (duration / stepInterval).toInt())
        val targetWindow = appDelegate.window()!!
        val scrollEvent = targetWindow.scrollEventAt(location = position)

        val perStepDelta = DpOffset(dx / steps.toFloat(), dy / steps.toFloat())
        repeat(steps) {
            delay(stepInterval.inWholeMilliseconds)
            scrollEvent.scrollBy(perStepDelta, targetWindow)
        }

        if (!performFling) {
            // Rest the fingers before lifting them, so the pan ends without a fling.
            delay(50.milliseconds)
        }
        scrollEvent.endScroll(targetWindow)
    }

    /**
     * Simulates a trackpad continuous pinch gesture as a stateful transform session anchored
     * at [position]. The gesture ramps the absolute scale linearly from `1.0` to [finalScale]
     * over [duration], emitting one `phase-Began`, multiple `phase-Changed`, and a final
     * `phase-Ended` event. All transform synthesis goes through the `UIEvent (CMPPinch)`
     * category in `UIEvent+Test.m`, which drives each [platform.UIKit.UIPinchGestureRecognizer]
     * directly so target-actions observe the proper `Began → Changed …→ Ended` lifecycle.
     */
    fun trackpadPinch(
        position: DpOffset,
        finalScale: Float,
        duration: Duration = 0.1.seconds,
        performFling: Boolean = false
    ) {
        val stepInterval = 16.milliseconds
        val steps = maxOf(1, (duration / stepInterval).toInt())
        val targetWindow = appDelegate.window()!!
        val pinchEvent = targetWindow.pinchEventAt(location = position, scale = 1.0)

        repeat(steps) { i ->
            delay(stepInterval.inWholeMilliseconds)
            val progress = (i + 1).toFloat() / steps.toFloat()
            val scale = 1.0 + (finalScale - 1.0) * progress
            pinchEvent.pinchBy(scale, targetWindow)
        }

        if (!performFling) {
            // Rest pinch before ending it, so the pinch ends without a fling.
            delay(50.milliseconds)
        }
        pinchEvent.endPinch(targetWindow)
    }

    /**
     * Simulates a drag gesture on the screen, moving the touch from its current location by specified x and y offsets
     * over a given duration.
     *
     * @param x The horizontal destination point. The default value does not change the current horizontal offset.
     * @param y The vertical destination point. The default value does not change the current vertical offset.
     * @param duration The duration of the drag gesture, specified as a Duration. Defaults to [DefaultDragDuration].
     * @return The same UITouch instance after completing the drag gesture.
     */
    fun UITouch.dragTo(x: Dp? = null, y: Dp? = null, duration: Duration = DefaultDragDuration): UITouch {
        val location = locationInView(null).toDpOffset()
        return dragTo(DpOffset(x ?: location.x, y ?: location.y), duration)
    }

    private fun AccessibilityTestNode.drag(
        fromPosition: DpRect.() -> DpOffset = { center() },
        toPosition: DpRect.() -> DpOffset = { center() },
        duration: Duration
    ): UITouch {
        val frame = frame ?: fail("frame is null")
        return touchDown(position = frame.fromPosition())
            .dragTo(frame.toPosition(), duration = duration)
    }

    fun AccessibilityTestNode.dragRight(
        duration: Duration = DefaultDragDuration
    ) = drag(
        fromPosition = { leftCenter().offsetBy(dx = 16.dp) },
        toPosition = { rightCenter().offsetBy(dx = (-16).dp) },
        duration = duration
    )

    fun AccessibilityTestNode.dragLeft(
        duration: Duration = DefaultDragDuration
    ) = drag(
        fromPosition = { rightCenter().offsetBy(dx = (-16).dp) },
        toPosition = { leftCenter().offsetBy(dx = 16.dp) },
        duration = duration
    )

    fun AccessibilityTestNode.swipe(
        fromPosition: DpRect.() -> DpOffset = { center() },
        toPosition: DpRect.() -> DpOffset = { center() },
        duration: Duration = DefaultSwipeDuration
    ) {
        val frame = frame ?: error("Internal error. Frame is missing.")
        return touchDown(frame.fromPosition())
            .dragTo(frame.toPosition(), duration)
            .up()
    }

    fun AccessibilityTestNode.swipeRight(
        duration: Duration = DefaultSwipeDuration
    ) = swipe(
        fromPosition = { leftCenter().offsetBy(dx = 16.dp) },
        toPosition = { rightCenter().offsetBy(dx = (-16).dp) },
        duration = duration
    )

    fun AccessibilityTestNode.swipeLeft(
        duration: Duration = DefaultSwipeDuration
    ) = swipe(
        fromPosition = { rightCenter().offsetBy(dx = (-16).dp) },
        toPosition = { leftCenter().offsetBy(dx = 16.dp) },
        duration = duration
    )
}

@OptIn(ExperimentalForeignApi::class)
internal class MockAppDelegate: NSObject(), UIApplicationDelegateProtocol {
    private var _window: UIWindow? = UIWindow(frame = UIScreen.mainScreen.bounds)
    override fun window(): UIWindow? = _window

    var animationSpeed: Float = UIKitInstrumentedTest.TestsAnimationSpeed
        set(value) {
            field = value
            applyAnimationSpeed()
        }
    private var isObservingWindowVisibility = false

    private var supportedInterfaceOrientations: UIInterfaceOrientationMask = UIInterfaceOrientationMaskAll

    private val infiniteAnimationPolicy = object : InfiniteAnimationPolicy {
        override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R {
            throw CancellationException("Infinite animations are disabled on tests")
        }
    }
    private var choreographerJob = Job()

    fun setUpWindow(viewController: UIViewController) {
        UIApplication.sharedApplication().setDelegate(this)

        val scene = UIApplication.sharedApplication().connectedScenes.first() as? UIWindowScene
            ?: error("No window scene found")

        val allWindows = scene.windows - _window

        _window?.backgroundColor = UIColor.systemBackgroundColor
        _window?.windowScene = scene

        choreographerJob.cancel()
        choreographerJob = Job()
        _window?.let {
            FrameChoreographer.configureForWindow(
                window = it,
                coroutineContext = Dispatchers.Main + infiniteAnimationPolicy + choreographerJob
            )
        }

        startObservingWindowVisibility()
        applyAnimationSpeed()

        _window?.rootViewController = viewController
        _window?.makeKeyAndVisible()

        allWindows.forEach {
            (it as UIWindow).setHidden(true)
        }
    }

    private fun applyAnimationSpeed() {
        _window?.applyAnimationSpeed()
        _window?.windowScene?.windows?.forEach { (it as UIWindow).applyAnimationSpeed() }
    }

    fun cleanUp() {
        stopObservingWindowVisibility()
        choreographerJob.cancel()
        val scene = UIApplication.sharedApplication().connectedScenes.first() as? UIWindowScene
        val allWindows = scene?.windows ?: emptyList<UIWindow>()

        UIApplication.sharedApplication().setDelegate(null)
        val window = UIWindow(frame = UIScreen.mainScreen.bounds)
        window.rootViewController = UIViewController()
        window.makeKeyAndVisible()
        window.windowScene = scene
        dispatch_async(dispatch_get_main_queue()) {
            window.windowScene = null
            window.resignKeyWindow()
        }

        _window?.resetAllGestures()
        _window?.resignKeyWindow()
        _window?.windowScene = null
        _window?.rootViewController = UIViewController()
        _window?.let(FrameChoreographer::disposeForWindow)
        _window = null

        allWindows.forEach {
            (it as UIWindow).setHidden(true)
        }
    }

    private fun startObservingWindowVisibility() {
        if (isObservingWindowVisibility) return
        isObservingWindowVisibility = true
        NSNotificationCenter.defaultCenter.addObserver(
            observer = this,
            selector = NSSelectorFromString(::windowDidBecomeVisible.name + ":"),
            name = UIWindowDidBecomeVisibleNotification,
            `object` = null
        )
    }

    private fun stopObservingWindowVisibility() {
        if (!isObservingWindowVisibility) return
        isObservingWindowVisibility = false
        NSNotificationCenter.defaultCenter.removeObserver(
            observer = this,
            name = UIWindowDidBecomeVisibleNotification,
            `object` = null
        )
    }

    @OptIn(BetaInteropApi::class)
    @ObjCAction
    fun windowDidBecomeVisible(arg: NSNotification) {
        (arg.`object` as? UIWindow)?.applyAnimationSpeed()
    }

    private fun UIWindow.applyAnimationSpeed() {
        layer.speed = animationSpeed
        FrameChoreographer.updateMotionSpeedForWindow(this)
    }

    /**
     * Applies the requested interface orientation if it differs from the current one.
     *
     * @return true if a rotation was requested, false if no change was necessary.
     */
    fun requestInterfaceOrientationChangeIfNeeded(
        requestedInterfaceOrientation: UIInterfaceOrientation
    ): Boolean {
        val currentInterfaceOrientation = window?.windowScene?.interfaceOrientation

        if (currentInterfaceOrientation == requestedInterfaceOrientation) return false

        supportedInterfaceOrientations = requestedInterfaceOrientation.toMask()

        CMPUIWindowSceneUtils.requestOrientationChangeForWindow(
            window,
            requestedInterfaceOrientation
        ) { error ->
            println("Failed to update interface orientation: ${error?.localizedDescription})")
        }

        return true
    }

    override fun application(
        application: UIApplication,
        supportedInterfaceOrientationsForWindow: UIWindow?
    ): UIInterfaceOrientationMask {
        return supportedInterfaceOrientations
    }
}

private val UIInterfaceOrientation.isLandscape: Boolean
    get() = this == UIInterfaceOrientationLandscapeLeft || this == UIInterfaceOrientationLandscapeRight

private fun UIInterfaceOrientation.toMask(): UIInterfaceOrientationMask = when (this) {
    UIInterfaceOrientationPortrait -> UIInterfaceOrientationMaskPortrait
    UIInterfaceOrientationPortraitUpsideDown -> UIInterfaceOrientationMaskPortraitUpsideDown
    UIInterfaceOrientationLandscapeLeft -> UIInterfaceOrientationMaskLandscapeLeft
    UIInterfaceOrientationLandscapeRight -> UIInterfaceOrientationMaskLandscapeRight
    else -> UIInterfaceOrientationMaskAll
}

internal fun MockAppDelegate.findLayersViewController(): ComposeLayersViewController {
    fun UIView.layersViewController(): ComposeLayersViewController? {
        (nextResponder as? ComposeLayersViewController)?.let {
            return it
        }
        for (subview in subviews) {
            subview as UIView
            subview.layersViewController()?.let {
                return it
            }
        }
        return null
    }
    val controller = window?.layersViewController()

    assertNotNull(controller, "${ComposeLayersViewController::class} not found in scene")
    return controller
}

internal fun UIKitInstrumentedTest.findFocusedUITextInput(): UITextInputProtocol? {
    val windowScene = viewController.view.window?.windowScene ?: return null

    fun findFirstResponder(view: UIView): UIView? {
        if (view.isFirstResponder) {
            return view
        }
        view.subviews.forEach { view ->
            findFirstResponder(view as UIView)?.let { return it }
        }
        return null
    }

    return windowScene.windows.reversed().filter {
        it as UIWindow
        it.isKeyWindow() && !it.isHidden()
    }.firstNotNullOfOrNull {
        findFirstResponder(view = it as UIView)
    } as? UITextInputProtocol
}

internal fun UIKitInstrumentedTest.focusedUITextInput(): UITextInputProtocol {
    val textInput = findFocusedUITextInput()
    assertNotNull(textInput, "No focused text input view")
    return textInput
}

internal fun UIKitInstrumentedTest.findAllUITextInputViews(): List<UIView> {
    val windowScene = viewController.view.window?.windowScene ?: return emptyList()

    fun collect(view: UIView, into: MutableList<UIView>) {
        if (view is UITextInputProtocol) {
            into.add(view)
        }
        view.subviews.forEach { collect(it as UIView, into) }
    }

    return buildList {
        windowScene.windows.reversed().forEach { collect(it as UIView, this) }
    }
}

/**
 * A registry to track roots for testing purposes in the context of the platform UI.
 * Implements the `PlatformContext.RootForTestListener` interface to manage the lifecycle
 * of roots being created and disposed.
 */
internal class RootForTestRegistry : PlatformContext.RootForTestListener {
    private val trackedRoots = mutableSetOf<PlatformRootForTest>()

    val roots: Set<PlatformRootForTest> get() = trackedRoots.toSet()

    override fun onRootForTestCreated(root: PlatformRootForTest) {
        trackedRoots.add(root)
    }

    override fun onRootForTestDisposed(root: PlatformRootForTest) {
        trackedRoots.remove(root)
    }
}

internal fun UIKitInstrumentedTest.allSemanticsNodes(): List<SemanticsNode> =
    rootForTestRegistry.roots.flatMap {
        it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

private fun UIKitInstrumentedTest.findSemanticsNodeOrNull(tag: String): SemanticsNode? {
    waitForIdle()
    return allSemanticsNodes().firstOrNull {
        it.config.getOrNull(SemanticsProperties.TestTag) == tag
    }
}

private fun UIKitInstrumentedTest.findSemanticsNode(tag: String): SemanticsNode =
    findSemanticsNodeOrNull(tag) ?: run {
        val knownTags = allSemanticsNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        error("No semantics node with testTag \"$tag\". Known tags: $knownTags")
    }

internal fun ComposeHostingViewController.waitForIdle() {
    UIKitInstrumentedTest.waitUntil { !this.hasInvalidations() }
}

internal fun ComposeHostingView.waitForIdle() {
    UIKitInstrumentedTest.waitUntil { !this.hasInvalidations() }
}

@OptIn(ExperimentalForeignApi::class)
internal fun UIKitInstrumentedTest.captureScreenshot(): UIImage? {
    val scale = UIScreen.mainScreen.scale
    val size = UIScreen.mainScreen.bounds.useContents { CGSizeMake(size.width, size.height) }

    UIGraphicsBeginImageContextWithOptions(size, false, scale)
    UIGraphicsGetCurrentContext() ?: return null

    val scene = appDelegate.window()?.windowScene ?: return null
    scene.windows.filterIsInstance<UIWindow>()
        .filter { !it.hidden && it.alpha > 0.0 }
        .sortedBy { it.windowLevel }
        .forEach { window ->
            window.drawViewHierarchyInRect(window.bounds, afterScreenUpdates = true)
        }

    val screenshot = UIGraphicsGetImageFromCurrentImageContext()
    UIGraphicsEndImageContext()

    return screenshot
}

internal fun UIKitInstrumentedTest.waitForContextMenu() {
    waitForIdle()
    waitUntil("Waiting for context menu to appear") { isContextMenuVisible }
    if (!available(OS.Ios to OSVersion(16))) {
        // The idleness does not track the UIMenuController animation
        delay(200)
    }
    waitForIdle()
}

internal val UIKitInstrumentedTest.isContextMenuVisible: Boolean get() {
    val menuClassName = if (available(OS.Ios to OSVersion(16))) {
        "_UIEditMenuContainerView"
    } else {
        "UICalloutBar"
    }

    return firstNodeOrNull { node ->
        node.element?.let { it::class.simpleName } == menuClassName
    } != null
}

internal fun UIViewController.setLayoutDirection(
    layoutDirection: UITraitEnvironmentLayoutDirection
) {
    if (available(OS.Ios to OSVersion(major = 17))) {
        traitOverrides.setLayoutDirection(layoutDirection)
    } else {
        setOverrideTraitCollection(
            collection = UITraitCollection.traitCollectionWithLayoutDirection(layoutDirection),
            forChildViewController = this
        )
    }
}

internal fun UIViewController.setPreferredContentSizeCategory(
    preferredContentSizeCategory: UIContentSizeCategory
) {
    if (available(OS.Ios to OSVersion(17))) {
        traitOverrides.setPreferredContentSizeCategory(preferredContentSizeCategory)
    } else {
        setOverrideTraitCollection(
            collection = UITraitCollection.traitCollectionWithPreferredContentSizeCategory(
                preferredContentSizeCategory
            ),
            forChildViewController = this,
        )
    }
}

internal fun UIKitInstrumentedTest.tapContextMenuButton(label: String) {
    if (available(OS.Ios to OSVersion(16))) {
        findNodeWithLabel(label).tap()
    } else {
        // Because on iOS < 16 the context menu is shown in a separate window,
        // it's not fully interactive with the default Tap action.
        findNodeWithLabel(label)
            .touchDown(useNodeWindow = true)
            .hold()
            .also { delay(100) }
            .up()
    }
}
