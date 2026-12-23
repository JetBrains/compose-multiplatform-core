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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.WeakReference
import androidx.compose.ui.test.captureScreenshot
import androidx.compose.ui.test.findLayersViewController
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.forEachSampledPixel
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.InteropMutableTransaction
import androidx.compose.ui.viewinterop.InteropSyncTransaction
import androidx.compose.ui.viewinterop.UIKitView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.Metal.MTLDeviceProtocol
import platform.Metal.MTLSharedEventProtocol
import platform.QuartzCore.CACurrentMediaTime
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIColor
import platform.UIKit.UINavigationController
import platform.UIKit.UISceneDidEnterBackgroundNotification
import platform.UIKit.UISceneWillEnterForegroundNotification
import platform.UIKit.UITraitCollection
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.addChildViewController
import platform.UIKit.didMoveToParentViewController
import platform.UIKit.setOverrideTraitCollection
import platform.UIKit.traitOverrides
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available

@OptIn(ExperimentalForeignApi::class)
class HybridMetalRedrawerStressTest {
    private var previousMetalModeOverride: MetalRenderingMode? = null

    @BeforeTest
    fun setUpHybridMode() {
        previousMetalModeOverride = metalRenderingModeOverride
        metalRenderingModeOverride = MetalRenderingMode.Hybrid
    }

    @AfterTest
    fun tearDownHybridMode() {
        metalRenderingModeOverride = previousMetalModeOverride
    }

    // S1: CMP-11097 push deadlock — continuously animating Compose screen pushed/popped 10x
    // inside UINavigationController (triggers v1.13.0 didMoveToWindow -> setNeedsSynchronousDraw).
    @Test
    fun testNavigationPushDuringContinuousAnimationDoesNotStall() = runUIKitInstrumentedTest {
        var animate by mutableStateOf(false)
        var frameTick by mutableIntStateOf(0)

        lateinit var navigationController: UINavigationController
        setupWindow {
            val composeVc = createViewControllerHostingCompose {
                LaunchedEffect(animate) {
                    while (animate) {
                        withFrameNanos {
                            frameTick++
                        }
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val t = frameTick % 60
                            drawRect(if (t % 2 == 0) Color.Red else Color.Blue)
                            // Non-trivial encoding load to keep renderingQueue busy during push.
                            repeat(120) { i ->
                                val x = ((i * 19 + t * 5) % size.width.toInt().coerceAtLeast(1)).toFloat()
                                val y = ((i * 29 + t * 3) % size.height.toInt().coerceAtLeast(1)).toFloat()
                                drawRect(
                                    color = Color.White.copy(alpha = 0.2f),
                                    topLeft = Offset(x, y),
                                    size = Size(24f, 24f),
                                )
                            }
                        }
                )
            }
            UINavigationController(rootViewController = composeVc).also {
                navigationController = it
            }
        }

        animate = true
        waitUntil("Initial animation frames drawn") { frameTick >= 5 }

        var maxStallMs = 0.0
        repeat(10) { i ->
            val pushedVc = UIViewController().apply {
                view.backgroundColor = UIColor.whiteColor
            }
            val t0 = CACurrentMediaTime()
            navigationController.pushViewController(pushedVc, animated = (i % 2 == 0))
            val pushMs = (CACurrentMediaTime() - t0) * 1000.0
            if (pushMs > maxStallMs) maxStallMs = pushMs

            delay(40)

            val t1 = CACurrentMediaTime()
            navigationController.popViewControllerAnimated(animated = (i % 2 == 0))
            val popMs = (CACurrentMediaTime() - t1) * 1000.0
            if (popMs > maxStallMs) maxStallMs = popMs

            delay(40)
        }

        animate = false
        waitForIdle(timeoutMillis = 5_000)

        assertTrue(
            maxStallMs < 200.0,
            "Main thread stalled for ${maxStallMs}ms during UINavigationController push/pop (CMP-11097 threshold: 200ms)"
        )
    }

    // S2: UIKitView full lifecycle — mount -> animate Compose -> move UIKitView -> idle update -> unmount -> restore fast path.
    @Test
    fun testUIKitViewLifecycleAndFastPathRestoration() = runUIKitInstrumentedTest {
        var showInterop by mutableStateOf(false)
        var composeColor by mutableStateOf(Color.Red)
        var interopBgColor by mutableStateOf(UIColor.greenColor)
        var interopOffsetDp by mutableIntStateOf(0)
        val interopView = UIView()

        setContent {
            Box(Modifier.fillMaxSize().background(composeColor)) {
                if (showInterop) {
                    UIKitView(
                        factory = { interopView },
                        modifier = Modifier
                            .offset(y = interopOffsetDp.dp)
                            .size(160.dp),
                        update = { view ->
                            view.backgroundColor = interopBgColor
                        },
                    )
                }
            }
        }

        // Initial sync draw must NOT prematurely flip presentsWithTransaction while idle.
        waitForIdle()

        val hybridView = assertNotNull(
            viewController.view.findHybridMetalView(),
            "Expected HybridMetalView when Hybrid mode is active"
        )
        val layer = hybridView.layer as CAMetalLayer
        assertTrue(layer.presentsWithTransaction, "Initial sync draw must keep presentsWithTransaction = true while idle")
        assertTrue(layer.isOpaque(), "Compose-only fast path must have opaque = true")

        // Next pure-Compose frame restores async direct-scanout fast path.
        composeColor = Color.Yellow
        waitForIdle()
        assertFalse(layer.presentsWithTransaction, "Next pure-Compose frame must restore presentsWithTransaction = false")
        assertTrue(layer.isOpaque(), "Compose-only fast path must have opaque = true")

        // Mount UIKitView.
        showInterop = true
        waitUntil("UIKitView mounted with green background") {
            interopView.window != null && interopView.backgroundColor == UIColor.greenColor
        }
        waitForIdle()

        assertTrue(layer.presentsWithTransaction, "Active interop must hold presentsWithTransaction = true")
        assertFalse(layer.isOpaque(), "Active interop must set opaque = false")

        // Animate Compose over static UIKitView.
        composeColor = Color.Magenta
        waitForIdle()
        composeColor = Color.Red
        waitForIdle()

        // Idle UIKitView.update without Compose draw (CMP-10604).
        interopBgColor = UIColor.blueColor
        waitUntil("Idle UIKitView.update applied") {
            interopView.backgroundColor == UIColor.blueColor
        }
        waitForIdle()

        // Move UIKitView across frames.
        for (offset in listOf(20, 40, 60, 80)) {
            interopOffsetDp = offset
            delay(16)
        }
        waitForIdle()

        // Verify screenshot sees blue interop pixels.
        var sawBlue = false
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 120) { _, _, c ->
            if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) sawBlue = true
        }
        assertTrue(sawBlue, "Expected blue UIKitView pixels on screen")

        // Unmount UIKitView (CMP-9850 / CMP-9885): opacity restores immediately while
        // presentsWithTransaction stays true until the next pure-Compose frame (avoiding VSync race).
        showInterop = false
        composeColor = Color.Yellow
        waitUntil("UIKitView detached from window") {
            interopView.window == null
        }
        waitForIdle()

        assertTrue(layer.presentsWithTransaction, "Transacted unmount must not flip presentsWithTransaction while idle")
        assertTrue(layer.isOpaque(), "Post-interop fast path must restore opaque = true")

        // Very next pure-Compose frame returns to presentsWithTransaction = false.
        composeColor = Color.Cyan
        waitForIdle()
        assertFalse(layer.presentsWithTransaction, "Next pure-Compose frame after unmount must restore presentsWithTransaction = false")
        assertTrue(layer.isOpaque(), "Post-interop fast path must keep opaque = true")

        assertNull(interopView.window, "Unmounted UIKitView must remain detached from window")
        var cyanSamples = 0
        var totalSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 80) { _, _, c ->
            totalSamples++
            if (c.green > 0.8f && c.blue > 0.8f && c.red < 0.2f) cyanSamples++
        }
        assertTrue(
            totalSamples > 0 && cyanSamples * 10 >= totalSamples * 8,
            "Expected settled Cyan screen, got $cyanSamples/$totalSamples"
        )
    }

    // S3: Rapid live resize + fractional pt sizes (CMP-9890 / CMP-9939 / Flutter #195954).
    @Test
    fun testRapidLiveResizeWithFractionalBounds() = runUIKitInstrumentedTest {
        var animate by mutableStateOf(false)
        var tick by mutableIntStateOf(0)
        var finalColor by mutableStateOf(Color.Red)

        lateinit var composeView: UIView
        setupWindow {
            val host = UIViewController()
            val child = createViewControllerHostingCompose {
                LaunchedEffect(animate) {
                    while (animate) {
                        withFrameNanos { tick++ }
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(if (animate) (if (tick % 2 == 0) Color.Red else Color.Blue) else finalColor)
                )
            }
            host.addChildViewController(child)
            composeView = child.view
            composeView.setFrame(CGRectMake(0.0, 0.0, 300.0, 400.0))
            host.view.addSubview(composeView)
            child.didMoveToParentViewController(host)
            host
        }

        animate = true
        waitUntil("Resize animation ticks started") { tick >= 2 }

        val sizes = listOf(
            300.33 to 400.67,
            300.5 to 401.5,
            301.67 to 402.33,
            250.25 to 350.75,
            320.1 to 500.9,
            180.4 to 220.6,
            390.0 to 600.0,
            275.33 to 410.67,
            345.5 to 512.5,
            290.67 to 480.33,
        )
        repeat(3) {
            for ((w, h) in sizes) {
                composeView.setFrame(CGRectMake(0.0, 0.0, w, h))
                composeView.layoutIfNeeded()
                delay(12)
            }
        }

        val finalW = 301.67
        val finalH = 403.33
        composeView.setFrame(CGRectMake(0.0, 0.0, finalW, finalH))
        composeView.layoutIfNeeded()
        animate = false
        finalColor = Color.Green
        waitForIdle()

        val hybridView = assertNotNull(composeView.findHybridMetalView())
        val layer = hybridView.layer as CAMetalLayer
        val scale = hybridView.contentScaleFactor
        val expectedW = (finalW * scale).roundToInt()
        val expectedH = (finalH * scale).roundToInt()
        layer.drawableSize.useContents {
            assertEquals(expectedW.toDouble(), width, "drawableSize.width must be integer-rounded")
            assertEquals(expectedH.toDouble(), height, "drawableSize.height must be integer-rounded")
        }

        var greenSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) greenSamples++
        }
        assertTrue(greenSamples > 0, "Expected Green pixels rendered at final fractional size")
    }

    // S4: ComposeLayersViewController dialog/popup lifecycle across 500ms off-window drain.
    @Test
    fun testPopupLifecycleAcrossOffWindowDrainTimeout() = runUIKitInstrumentedTest {
        var showPopup by mutableStateOf(false)
        var popupColor by mutableStateOf(Color.Red)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            if (showPopup) {
                Popup(
                    alignment = Alignment.Center,
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    Box(Modifier.size(180.dp).background(popupColor))
                }
            }
        }

        // Open and animate popup.
        showPopup = true
        waitForIdle()
        popupColor = Color.Blue
        waitForIdle()

        var sawBlue = false
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 120) { _, _, c ->
            if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) sawBlue = true
        }
        assertTrue(sawBlue, "Expected Blue popup before dismiss")

        val layersMetalView = assertNotNull(
            appDelegate.findLayersViewController().metalView.view as? HybridMetalView,
            "Expected HybridMetalView on layers controller"
        )

        // Dismiss and wait > 600ms off-window: swapchain drawables are released (drawableSize == 0)
        // while GpuContext stays warm (released only on memory warning).
        showPopup = false
        waitForIdle()
        delay(650)

        assertTrue(
            layersMetalView.redrawer.hasGpuContext,
            "Off-window detach without memory warning must keep GpuContext warm"
        )
        (layersMetalView.layer as CAMetalLayer).drawableSize.useContents {
            assertTrue(
                width <= 1.0 && height <= 1.0,
                "Off-window 500ms timer must shrink CAMetalLayer drawableSize to <=1x1, got ${width}x${height}"
            )
        }

        // Reopen with Green and verify clean redraw after cache purge.
        popupColor = Color.Green
        showPopup = true
        waitForIdle()

        var sawGreen = false
        var sawStaleBlue = false
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 120) { _, _, c ->
            if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) sawGreen = true
            if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) sawStaleBlue = true
        }
        assertTrue(sawGreen, "Expected Green popup after reopen")
        assertFalse(sawStaleBlue, "Stale Blue popup content must not appear after reopen")
    }

    // S5: Backgrounding (awaitRenderingCompletion) & disposal under active animation load.
    @Test
    fun testAwaitRenderingCompletionAndDisposeUnderAnimationLoad() = runUIKitInstrumentedTest {
        var animate by mutableStateOf(false)
        var tick by mutableIntStateOf(0)

        setContent {
            LaunchedEffect(animate) {
                while (animate) {
                    withFrameNanos { tick++ }
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (tick % 2 == 0) Color.Red else Color.Blue)
            )
        }

        animate = true
        waitUntil("Animation started") { tick >= 4 }

        val containerView = assertNotNull(viewController.view.findComposeContainerView())
        val redrawer = assertNotNull(containerView.redrawer)

        repeat(5) {
            delay(20)
            redrawer.awaitRenderingCompletion()
            val tickAtPause = tick
            waitUntil("Animation resumed after awaitRenderingCompletion #$it") {
                tick > tickAtPause + 1
            }
        }

        // Dispose scene mid-animation and verify no crash/hang and hasInvalidations converges to false.
        stopComposeScene()
        assertFalse(
            redrawer.hasInvalidations,
            "hasInvalidations must be false after mid-animation dispose"
        )
    }

    // S6: Burst frame coalescing + sync draw interleave (CMP-10208 / PR #3707).
    @Test
    fun testBurstFrameCoalescingAndSyncDrawInterleave() = runUIKitInstrumentedTest {
        val palette = listOf(Color.Red, Color.Blue, Color.Yellow, Color.Magenta, Color.Green)
        var currentColor by mutableStateOf(Color.Red)

        setContent {
            Box(Modifier.fillMaxSize().background(currentColor))
        }

        val containerView = assertNotNull(viewController.view.findComposeContainerView())
        val redrawer = assertNotNull(containerView.redrawer)

        repeat(20) { i ->
            currentColor = palette[i % palette.size]
            if (i % 5 == 0) {
                // Interleave synchronous render with async burst.
                redrawer.render(waitUntilCompletion = true)
            } else {
                delay(4)
            }
        }

        currentColor = Color.Cyan
        waitForIdle(timeoutMillis = 5_000)

        var cyanSamples = 0
        var totalSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 80) { _, _, c ->
            totalSamples++
            if (abs(c.red) < 0.1f && c.green > 0.85f && c.blue > 0.85f) cyanSamples++
        }
        assertTrue(
            totalSamples > 0 && cyanSamples * 10 >= totalSamples * 9,
            "Expected latest frame (Cyan) after burst coalescing + sync interleave, got $cyanSamples/$totalSamples"
        )
    }

    @Test
    fun testForcedTransactionClearRestoresAsyncFastPathOnNextPureComposeDraw() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Blue)
        setContent {
            Box(Modifier.fillMaxSize().background(color))
        }
        waitForIdle()

        val hybridView = assertNotNull(viewController.view.findHybridMetalView())
        val layer = hybridView.layer as CAMetalLayer
        val redrawer = hybridView.redrawer

        color = Color.Yellow
        waitForIdle()
        assertFalse(layer.presentsWithTransaction, "Pure-Compose draw must settle to presentsWithTransaction = false")

        redrawer.isForcedToPresentWithTransactionEveryFrame = true
        redrawer.render(waitUntilCompletion = false)
        assertTrue(layer.presentsWithTransaction, "Forced transaction frame must set presentsWithTransaction = true")

        // Clearing the flag must NOT flip presentsWithTransaction while idle (prevents VSync race).
        redrawer.isForcedToPresentWithTransactionEveryFrame = false
        delay(50)
        assertTrue(
            layer.presentsWithTransaction,
            "Clearing isForcedToPresentWithTransactionEveryFrame must keep presentsWithTransaction = true until next draw"
        )

        // Very next pure-Compose frame restores async fast path.
        redrawer.render(waitUntilCompletion = false)
        waitForIdle()
        assertFalse(layer.presentsWithTransaction, "Next pure-Compose frame must restore presentsWithTransaction = false")
    }

    @Test
    fun testPureComposePopupDismissalDoesNotForceTransactedPath() = runUIKitInstrumentedTest {
        var showFirst by mutableStateOf(true)
        var showSecond by mutableStateOf(true)
        var firstColor by mutableStateOf(Color.Blue)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            if (showFirst) {
                Popup(
                    alignment = Alignment.TopStart,
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    Box(Modifier.size(80.dp).background(firstColor))
                }
            }
            if (showSecond) {
                Popup(
                    alignment = Alignment.BottomEnd,
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    Box(Modifier.size(80.dp).background(Color.Red))
                }
            }
        }
        waitForIdle()

        val layersView = assertNotNull(appDelegate.findLayersViewController().metalView.view as? HybridMetalView)
        val layer = layersView.layer as CAMetalLayer

        firstColor = Color.Green
        waitForIdle()
        assertFalse(layer.presentsWithTransaction, "Pure-Compose popup draw must settle to async path")

        showSecond = false
        waitForIdle()

        assertFalse(
            layer.presentsWithTransaction,
            "Dismissing pure-Compose popup with sibling must not force presentsWithTransaction = true"
        )
    }

    @Test
    fun testSetBoundsUpdatesDrawableSizeAndZeroBoundsRecoversCleanly() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Red)
        var drawnSize = Size.Zero
        var drawnColor = Color.Unspecified
        lateinit var composeView: UIView

        setupWindow {
            val host = UIViewController()
            val child = createViewControllerHostingCompose {
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawnSize = size
                            drawnColor = color
                            drawRect(color)
                        }
                )
            }
            host.addChildViewController(child)
            composeView = child.view
            composeView.setFrame(CGRectMake(0.0, 0.0, 200.0, 200.0))
            host.view.addSubview(composeView)
            child.didMoveToParentViewController(host)
            host
        }
        waitForIdle()

        val hybridView = assertNotNull(composeView.findHybridMetalView())
        val layer = hybridView.layer as CAMetalLayer
        val scale = hybridView.contentScaleFactor

        hybridView.setBounds(CGRectMake(0.0, 0.0, 150.0, 180.0))
        layer.drawableSize.useContents {
            assertEquals((150.0 * scale).roundToInt().toDouble(), width)
            assertEquals((180.0 * scale).roundToInt().toDouble(), height)
        }

        // Collapse to 0x0 during invalidation, verify drawableSize resets and waitForIdle converges.
        color = Color.Blue
        composeView.setFrame(CGRectMake(0.0, 0.0, 0.0, 0.0))
        composeView.layoutIfNeeded()
        waitForIdle()
        assertFalse(hybridView.redrawer.hasInvalidations, "Zero-size bounds must not hang hasInvalidations")
        layer.drawableSize.useContents {
            assertTrue(
                width <= 1.0 && height <= 1.0,
                "0x0 collapse must shrink drawableSize to <=1x1, got ${width}x${height}"
            )
        }

        val expectedPx = (200.0 * scale).roundToInt().toFloat()
        drawnSize = Size.Zero
        drawnColor = Color.Unspecified
        composeView.setFrame(CGRectMake(0.0, 0.0, 200.0, 200.0))
        composeView.layoutIfNeeded()
        // ComposeHostingView applies size transitions asynchronously (not tracked by waitForIdle).
        waitUntil("Restored 200x200 Blue frame drawn after size transition") {
            !hybridView.redrawer.isForcedToPresentWithTransactionEveryFrame &&
                drawnColor == Color.Blue &&
                drawnSize.width >= expectedPx - 1f &&
                drawnSize.height >= expectedPx - 1f
        }
        waitForIdle()

        var blueSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) blueSamples++
        }
        assertTrue(blueSamples > 0, "Expected Blue pixels after restoring from 0x0 bounds")
    }

    @Test
    fun testBackgroundSuppressesRenderAndForegroundRecovers() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Red)
        var drawCount = 0

        setContent {
            Box(
                Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawCount++
                        drawRect(color)
                    }
            )
        }
        waitForIdle()

        val containerView = assertNotNull(viewController.view.findComposeContainerView())
        val redrawer = assertNotNull(containerView.redrawer)
        val windowScene = assertNotNull(viewController.view.window?.windowScene)

        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneDidEnterBackgroundNotification,
            `object` = windowScene,
        )
        val drawsAfterBg = drawCount
        color = Color.Green
        redrawer.render(waitUntilCompletion = false)
        redrawer.render(waitUntilCompletion = true)
        assertEquals(drawsAfterBg, drawCount, "Backgrounded redrawer must not record or submit draws")
        assertTrue(redrawer.needsRedraw, "Backgrounded draw request must mark needsRedraw")

        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneWillEnterForegroundNotification,
            `object` = windowScene,
        )
        waitForIdle()

        var greenSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) greenSamples++
        }
        assertTrue(greenSamples > 0, "Expected Green frame rendered after foreground resume")
    }

    @Test
    fun testSingleFrameImpulseSurvivesDetachAndReattachWithSameBounds() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Red)
        lateinit var hostView: UIView
        lateinit var composeView: UIView

        setupWindow {
            val host = UIViewController()
            val child = createViewControllerHostingCompose {
                Box(Modifier.fillMaxSize().background(color))
            }
            host.addChildViewController(child)
            hostView = host.view
            composeView = child.view
            composeView.setFrame(CGRectMake(0.0, 0.0, 240.0, 240.0))
            hostView.addSubview(composeView)
            child.didMoveToParentViewController(host)
            host
        }
        waitForIdle()

        color = Color.Blue
        composeView.removeFromSuperview()
        hostView.addSubview(composeView)
        waitForIdle()

        var blueSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) blueSamples++
        }
        assertTrue(blueSamples > 0, "Expected single-frame impulse to survive detach/reattach with same bounds")
    }

    @Test
    fun testExceptionInInteropTransactionResetsOpacityAndPreservesDrawablePool() {
        var currentTx: InteropSyncTransaction = InteropMutableTransaction(isInteropActive = true)
        var needsSync = true
        val view = HybridMetalView(
            retrieveInteropTransaction = { currentTx },
            needsInteropSync = { needsSync },
        ) { canvas ->
            canvas.clear(org.jetbrains.skia.Color.RED)
        }
        try {
            view.setFrame(CGRectMake(0.0, 0.0, 64.0, 64.0))
            view.redrawer.setAttachedToWindow(true)

            // First frame activates interop (opaque = false).
            view.redrawer.render(waitUntilCompletion = false)
            val layer = view.layer as CAMetalLayer
            assertFalse(layer.isOpaque(), "Active interop must set opaque = false")

            // Unmount transaction throws; isInteropActive must still reset to false (opaque = true).
            val throwingUnmount = InteropMutableTransaction(isInteropActive = false).apply {
                scheduleFrameSynchronizedAction { error("sentinel") }
            }
            currentTx = throwingUnmount
            assertFailsWith<IllegalStateException> {
                view.redrawer.render(waitUntilCompletion = false)
            }
            assertTrue(layer.isOpaque(), "Exception in unmount transaction must still restore opaque = true")

            // Repeated transacted draws must not exhaust CAMetalLayer's 3-drawable pool.
            needsSync = false
            currentTx = InteropSyncTransaction.Empty
            repeat(15) {
                view.redrawer.render(waitUntilCompletion = true)
            }
        } finally {
            view.dispose()
        }
    }

    @Test
    fun testExceptionInDrawResetsPictureRecorderAndAllowsSubsequentFrames() {
        var shouldThrow = true
        var completedDraws = 0
        val view = HybridMetalView(
            retrieveInteropTransaction = { InteropSyncTransaction.Empty },
            needsInteropSync = { false },
        ) { canvas ->
            if (shouldThrow) {
                error("draw-sentinel")
            }
            canvas.clear(org.jetbrains.skia.Color.GREEN)
            completedDraws++
        }
        try {
            view.setFrame(CGRectMake(0.0, 0.0, 64.0, 64.0))
            view.redrawer.setAttachedToWindow(true)

            assertFailsWith<IllegalStateException> {
                view.redrawer.render(waitUntilCompletion = false)
            }
            assertFalse(view.redrawer.hasInvalidations, "Failed draw must not leave hasInvalidations stuck")

            shouldThrow = false
            view.redrawer.render(waitUntilCompletion = true)
            assertEquals(1, completedDraws, "Subsequent draw after exception must record and render cleanly")
        } finally {
            view.dispose()
        }
    }

    @OptIn(BetaInteropApi::class, NativeRuntimeApi::class)
    @Test
    fun testDisposedHybridMetalViewDeallocatesAfterRemoveFromSuperview() = runUIKitInstrumentedTest {
        lateinit var hostView: UIView
        setupWindow {
            UIViewController().also { hostView = it.view }
        }
        val weakView = createAndDisposeHybridMetalView(hostView)
        var deallocated = false
        // Must deallocate well under the old 500ms off-window drain timeout (proves no zombie coroutine).
        repeat(8) {
            delay(30)
            GC.collect()
            if (weakView.get() == null) {
                deallocated = true
                return@repeat
            }
        }
        assertTrue(
            deallocated,
            "Disposed HybridMetalView must deallocate promptly without zombie off-window coroutines, still held: ${weakView.get()}"
        )
    }

    @OptIn(BetaInteropApi::class)
    private fun createAndDisposeHybridMetalView(hostView: UIView): WeakReference<HybridMetalView> =
        autoreleasepool {
            val container = UIView(frame = CGRectMake(0.0, 0.0, 100.0, 100.0))
            hostView.addSubview(container)
            val view = HybridMetalView({ InteropSyncTransaction.Empty }, { false }) {
                it.clear(org.jetbrains.skia.Color.BLUE)
            }
            view.setFrame(CGRectMake(0.0, 0.0, 100.0, 100.0))
            container.addSubview(view)
            view.redrawer.render(waitUntilCompletion = true)
            val ref = WeakReference(view)
            // Mirrors ComposeContainerView.updateMetalView(null): dispose() runs before removeFromSuperview().
            view.dispose()
            view.removeFromSuperview()
            container.removeFromSuperview()
            ref
        }

    @Test
    fun testComplexSkiaBlendBlurAndSnapshots() = runUIKitInstrumentedTest {
        setContent {
            Box(Modifier.fillMaxSize().background(Color.Red)) {
                // Direct root-canvas dst-reading blend (fails silently if CAMetalLayer.framebufferOnly = true).
                Box(
                    Modifier
                        .size(160.dp)
                        .align(Alignment.TopCenter)
                        .drawBehind {
                            drawRect(color = Color.Blue, blendMode = BlendMode.Difference)
                        }
                )
                Box(
                    Modifier
                        .size(140.dp)
                        .align(Alignment.BottomCenter)
                        .blur(4.dp)
                        .background(Color.Green)
                )
            }
        }
        waitForIdle()
        val screenshot = assertNotNull(captureScreenshot())
        var sawMagenta = false
        var sawGreen = false
        screenshot.forEachSampledPixel(maxSamples = 200) { _, _, c ->
            if (c.red > 0.8f && c.blue > 0.8f && c.green < 0.2f) sawMagenta = true
            if (c.green > 0.6f && c.red < 0.3f && c.blue < 0.3f) sawGreen = true
        }
        assertTrue(sawMagenta, "Expected Magenta pixels from root-canvas BlendMode.Difference")
        assertTrue(sawGreen, "Expected Green pixels from Modifier.blur")
    }

    @Test
    fun testBackgroundDetachForegroundReattachSameSceneRecovers() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Red)
        lateinit var hostView: UIView
        lateinit var composeView: UIView

        setupWindow {
            val host = UIViewController()
            val child = createViewControllerHostingCompose {
                Box(Modifier.fillMaxSize().background(color))
            }
            host.addChildViewController(child)
            hostView = host.view
            composeView = child.view
            composeView.setFrame(CGRectMake(0.0, 0.0, 240.0, 240.0))
            hostView.addSubview(composeView)
            child.didMoveToParentViewController(host)
            host
        }
        waitForIdle()

        val windowScene = assertNotNull(hostView.window?.windowScene)
        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneDidEnterBackgroundNotification,
            `object` = windowScene,
        )
        // Detach while backgrounded; foreground notification arrives while detached.
        composeView.removeFromSuperview()
        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneWillEnterForegroundNotification,
            `object` = windowScene,
        )
        // Reattach to the same UIWindowScene and update Compose state.
        color = Color.Green
        hostView.addSubview(composeView)
        waitForIdle()

        var greenSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) greenSamples++
        }
        assertTrue(greenSamples > 0, "Expected Green frame after background -> detach -> foreground -> reattach to same scene")
    }

    @Test
    fun testDetachedInteropLayerDoesNotLeakIsInteropActiveToSiblingPopup() = runUIKitInstrumentedTest {
        var showInteropPopup by mutableStateOf(true)
        var siblingColor by mutableStateOf(Color.Blue)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            Popup(
                alignment = Alignment.TopStart,
                onDismissRequest = {},
                properties = PopupProperties(usePlatformInsets = false),
            ) {
                Box(Modifier.size(80.dp).background(siblingColor))
            }
            if (showInteropPopup) {
                Popup(
                    alignment = Alignment.BottomEnd,
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    UIKitView(
                        factory = {
                            UIView().apply { backgroundColor = UIColor.redColor }
                        },
                        modifier = Modifier.size(80.dp),
                    )
                }
            }
        }
        waitForIdle()

        val layersView = assertNotNull(appDelegate.findLayersViewController().metalView.view as? HybridMetalView)
        val layer = layersView.layer as CAMetalLayer
        assertTrue(layer.presentsWithTransaction, "Active interop popup must set presentsWithTransaction = true")

        showInteropPopup = false
        waitForIdle()

        // Next pure-Compose frame on the remaining sibling popup must return to async fast path.
        siblingColor = Color.Green
        waitForIdle()
        assertFalse(
            layer.presentsWithTransaction,
            "Detaching an interop layer must not leak isInteropActive = true to remaining pure-Compose layers"
        )
    }

    @Test
    fun testReopenedLayersDialogUsesSynchronousDrawAndMemoryWarningClearsDrawables() =
        runUIKitInstrumentedTest {
            var showDialog by mutableStateOf(true)
            var dialogColor by mutableStateOf(Color.Red)

            setContent {
                Box(Modifier.fillMaxSize().background(Color.White))
                if (showDialog) {
                    Dialog(
                        onDismissRequest = {},
                        properties = DialogProperties(
                            usePlatformDefaultWidth = false,
                            usePlatformInsets = false,
                            scrimColor = Color.Transparent,
                        )
                    ) {
                        Box(Modifier.fillMaxSize().background(dialogColor))
                    }
                }
            }
            waitForIdle()

            val layersView = assertNotNull(appDelegate.findLayersViewController().metalView.view as? HybridMetalView)
            val layersLayer = layersView.layer as CAMetalLayer

            // Settle to async path while dialog #1 is visible.
            dialogColor = Color.Blue
            waitForIdle()
            assertFalse(layersLayer.presentsWithTransaction)

            // Dismiss dialog #1 and immediately (<500ms) reopen dialog #2 with Green.
            showDialog = false
            waitUntil("Layers view detached after dialog dismiss") { layersView.window == null }
            val syncRendersBeforeReopen = layersView.redrawer.synchronousRenderCount
            dialogColor = Color.Green
            showDialog = true
            waitForIdle()

            // Re-attach must trigger a synchronous transacted draw to atomically replace the stale front buffer.
            assertTrue(
                layersView.redrawer.synchronousRenderCount > syncRendersBeforeReopen,
                "Re-opening ComposeLayersViewController must draw synchronously on re-attach"
            )
            var sawGreen = false
            var sawStaleBlue = false
            captureScreenshot()!!.forEachSampledPixel(maxSamples = 120) { _, _, c ->
                if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) sawGreen = true
                if (c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f) sawStaleBlue = true
            }
            assertTrue(sawGreen, "Expected Green dialog after immediate reopen")
            assertFalse(sawStaleBlue, "Stale Blue dialog must not flash after immediate reopen")

            // Off-window memory warning must immediately shrink CAMetalLayer drawableSize and close GpuContext.
            showDialog = false
            waitUntil("Layers view detached before memory warning") { layersView.window == null }
            NSNotificationCenter.defaultCenter.postNotificationName(
                UIApplicationDidReceiveMemoryWarningNotification,
                `object` = null,
            )
            assertFalse(layersView.redrawer.hasGpuContext, "Memory warning while detached must close GpuContext")
            layersLayer.drawableSize.useContents {
                assertTrue(
                    width <= 1.0 && height <= 1.0,
                    "Memory warning while detached must shrink drawableSize to <=1x1, got ${width}x${height}"
                )
            }
        }

    @Test
    fun testReentrantDisposeInsideDrawDoesNotCrash() {
        // Case 1: re-entrant dispose() during draw() returning normally.
        lateinit var view1: HybridMetalView
        view1 = HybridMetalView(
            retrieveInteropTransaction = { InteropSyncTransaction.Empty },
            needsInteropSync = { false },
        ) {
            view1.dispose()
        }
        view1.setFrame(CGRectMake(0.0, 0.0, 64.0, 64.0))
        view1.redrawer.setAttachedToWindow(true)
        view1.redrawer.render(waitUntilCompletion = false)
        assertFalse(view1.redrawer.hasInvalidations)
        assertFalse(view1.redrawer.hasGpuContext)

        // Case 2: re-entrant dispose() followed by throw inside draw().
        lateinit var view2: HybridMetalView
        view2 = HybridMetalView(
            retrieveInteropTransaction = { InteropSyncTransaction.Empty },
            needsInteropSync = { false },
        ) {
            view2.dispose()
            error("reentrant-dispose-sentinel")
        }
        view2.setFrame(CGRectMake(0.0, 0.0, 64.0, 64.0))
        view2.redrawer.setAttachedToWindow(true)
        assertFailsWith<IllegalStateException> {
            view2.redrawer.render(waitUntilCompletion = false)
        }
        assertFalse(view2.redrawer.hasInvalidations)
        assertFalse(view2.redrawer.hasGpuContext)
    }

    @Test
    fun testTraitCollectionDisplayScaleOverrideKeepsFullComposeSceneVisible() =
        runUIKitInstrumentedTest(useHostingView = true) {
            lateinit var host: UIViewController
            lateinit var child: UIViewController

            setupWindow {
                host = UIViewController()
                child = createViewControllerHostingCompose {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawBehind {
                                drawRect(Color.Red)
                                drawRect(Color.Blue, topLeft = Offset(size.width / 2f, 0f))
                            }
                    )
                }
                host.addChildViewController(child)
                child.view.setFrame(host.view.bounds)
                host.view.addSubview(child.view)
                child.didMoveToParentViewController(host)
                host
            }

            val hybridView = assertNotNull(child.view.findHybridMetalView())
            val layer = hybridView.layer as CAMetalLayer
            val expectedScreenScale = assertNotNull(hybridView.window?.screen?.scale)

            fun countBlueHalfPixels(): Int {
                var blue = 0
                captureScreenshot()!!.forEachSampledPixel(maxSamples = 200) { _, _, pixel ->
                    if (pixel.blue > 0.8f && pixel.red < 0.2f) blue++
                }
                return blue
            }

            val blueBefore = countBlueHalfPixels()
            assertTrue(blueBefore > 40, "Expected right half to render Blue initially (got $blueBefore)")

            if (available(OS.Ios to OSVersion(major = 17))) {
                child.traitOverrides.setDisplayScale(1.0)
            } else {
                host.setOverrideTraitCollection(
                    collection = UITraitCollection.traitCollectionWithDisplayScale(1.0),
                    forChildViewController = child,
                )
            }
            child.view.layoutIfNeeded()
            waitUntil("Child receives overridden trait displayScale") {
                hybridView.traitCollection.displayScale == 1.0
            }
            waitForIdle()

            assertEquals(expectedScreenScale, hybridView.contentScaleFactor)
            assertEquals(expectedScreenScale, layer.contentsScale)
            val blueAfter = countBlueHalfPixels()
            assertTrue(
                blueAfter >= blueBefore - 3,
                "Right half disappeared after displayScale trait override ($blueAfter vs $blueBefore)",
            )
        }

    @Test
    fun testSurfaceDetachmentResolvesPendingFrameImmediately() =
        runUIKitInstrumentedTest(useHostingView = true) {
            metalRenderingModeOverride = MetalRenderingMode.Surface
            val host = UIViewController()
            setupWindow { host }
            val container = ComposeContainerView(useOpaqueConfiguration = true, transparentForTouches = false)
            val surfaceView = SurfaceMetalView({ InteropSyncTransaction.Empty }) {
                it.clear(org.jetbrains.skia.Color.RED)
            }
            container.updateMetalView(surfaceView.holder)
            container.setFrame(CGRectMake(0.0, 0.0, 150.0, 150.0))
            host.view.addSubview(container)
            try {
                container.layoutIfNeeded()
                waitForIdle()
                surfaceView.redrawer.render(waitUntilCompletion = false)
                assertTrue(surfaceView.redrawer.hasInvalidations)
                container.removeFromSuperview()
                assertFalse(
                    surfaceView.redrawer.hasInvalidations,
                    "Surface detach must drain pending frame immediately",
                )
            } finally {
                surfaceView.redrawer.awaitRenderingCompletion()
                container.updateMetalView(null)
            }
        }

    @Test
    fun testSubPixelBoundsResetsDrawableSizeAndIdleZeroCollapseRecovers() {
        var drawCount = 0
        val view = HybridMetalView(
            retrieveInteropTransaction = { InteropSyncTransaction.Empty },
            needsInteropSync = { false },
        ) { canvas ->
            drawCount++
            canvas.clear(org.jetbrains.skia.Color.GREEN)
        }
        try {
            view.setFrame(CGRectMake(0.0, 0.0, 200.0, 200.0))
            view.redrawer.setAttachedToWindow(true)
            view.redrawer.render(waitUntilCompletion = true)
            val layer = view.layer as CAMetalLayer
            val scale = view.contentScaleFactor

            // Sub-pixel non-empty bounds (widthPx == 0) must purge large backbuffers (<=1x1) and avoid GPU submit.
            view.setBounds(CGRectMake(0.0, 0.0, 0.1, 200.0))
            layer.drawableSize.useContents {
                assertTrue(
                    width <= 1.0 && height <= 1.0,
                    "Sub-pixel widthPx == 0 must shrink drawableSize to <=1x1, got ${width}x${height}"
                )
            }
            assertTrue(view.redrawer.needsRedraw)
            val syncRendersBeforeSubPixel = view.redrawer.synchronousRenderCount
            view.redrawer.render(waitUntilCompletion = true)
            assertEquals(
                syncRendersBeforeSubPixel,
                view.redrawer.synchronousRenderCount,
                "Sub-pixel bounds must not submit a Metal frame"
            )
            assertFalse(view.redrawer.hasInvalidations)

            // Restore to identical 200x200 bounds: drawableSize and rendering must recover.
            view.setBounds(CGRectMake(0.0, 0.0, 200.0, 200.0))
            layer.drawableSize.useContents {
                assertEquals((200.0 * scale).roundToInt().toDouble(), width)
                assertEquals((200.0 * scale).roundToInt().toDouble(), height)
            }
            val drawsBeforeRestore = drawCount
            view.redrawer.render(waitUntilCompletion = true)
            assertEquals(drawsBeforeRestore + 1, drawCount)
            assertEquals(syncRendersBeforeSubPixel + 1, view.redrawer.synchronousRenderCount)
        } finally {
            view.dispose()
        }
    }

    @Test
    fun testDetachedContainerReceivesSceneBackgroundNotification() = runUIKitInstrumentedTest {
        var color by mutableStateOf(Color.Red)
        var drawCount = 0
        lateinit var hostView: UIView
        lateinit var composeView: UIView

        setupWindow {
            val host = UIViewController()
            val child = createViewControllerHostingCompose {
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawCount++
                            drawRect(color)
                        }
                )
            }
            host.addChildViewController(child)
            hostView = host.view
            composeView = child.view
            composeView.setFrame(CGRectMake(0.0, 0.0, 200.0, 200.0))
            hostView.addSubview(composeView)
            child.didMoveToParentViewController(host)
            host
        }
        waitForIdle()

        val containerView = assertNotNull(composeView.findComposeContainerView())
        val redrawer = assertNotNull(containerView.redrawer)
        val windowScene = assertNotNull(hostView.window?.windowScene)

        // Detach container, then send scene background notification while window == null.
        composeView.removeFromSuperview()
        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneDidEnterBackgroundNotification,
            `object` = windowScene,
        )
        val drawsWhileDetached = drawCount
        color = Color.Green
        redrawer.render(waitUntilCompletion = false)
        assertEquals(drawsWhileDetached, drawCount, "Detached container must still honor scene background notification")
        assertTrue(redrawer.needsRedraw, "Backgrounded draw while detached must mark needsRedraw")

        // Return to foreground and reattach: container must recover and draw Green.
        NSNotificationCenter.defaultCenter.postNotificationName(
            UISceneWillEnterForegroundNotification,
            `object` = windowScene,
        )
        hostView.addSubview(composeView)
        waitForIdle()

        var greenSamples = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, c ->
            if (c.green > 0.8f && c.red < 0.2f && c.blue < 0.2f) greenSamples++
        }
        assertTrue(greenSamples > 0, "Expected Green frame after detached background -> foreground -> reattach")
    }

    @Test
    fun testOffWindowPurgeRetriesAfterInflightGpuTimeout() = runUIKitInstrumentedTest {
        lateinit var hostView: UIView
        val view = HybridMetalView(
            retrieveInteropTransaction = { InteropSyncTransaction.Empty },
            needsInteropSync = { false },
        ) { canvas ->
            canvas.clear(org.jetbrains.skia.Color.BLUE)
        }
        setupWindow {
            UIViewController().also { vc ->
                hostView = vc.view
                view.setFrame(CGRectMake(0.0, 0.0, 160.0, 160.0))
                hostView.addSubview(view)
            }
        }
        waitForIdle()

        val layer = view.layer as CAMetalLayer
        @Suppress("USELESS_CAST")
        val device = assertNotNull(layer.device as? MTLDeviceProtocol)
        val sharedQueue = CachedMetalCommandQueue.acquire(device)
        val gateEvent: MTLSharedEventProtocol = assertNotNull(device.newSharedEvent())
        try {
            view.redrawer.render(waitUntilCompletion = true)
            layer.drawableSize.useContents {
                assertTrue(width > 1.0 && height > 1.0, "Initial drawableSize must be > 1x1")
            }

            // Hold the shared command queue on the GPU so the next async Compose command buffer
            // stays genuinely in-flight past a short drain timeout.
            val gateBuffer = assertNotNull(sharedQueue.commandBuffer())
            gateBuffer.encodeWaitForEvent(gateEvent, value = 1uL)
            gateBuffer.commit()

            view.redrawer.inflightWaitTimeoutNanos = 5_000_000L
            view.redrawer.render(waitUntilCompletion = false)
            waitUntil("Async render must commit command buffer") {
                view.redrawer.activeInflightCommandBuffersCount > 0
            }

            view.removeFromSuperview()
            NSNotificationCenter.defaultCenter.postNotificationName(
                UIApplicationDidReceiveMemoryWarningNotification,
                `object` = null,
            )

            // While the GPU command buffer is still in flight, neither context nor drawables may
            // be torn down prematurely, and a deferred completion-driven purge must be armed.
            assertTrue(view.redrawer.hasGpuContext, "GpuContext must not close while GPU buffer is in flight")
            layer.drawableSize.useContents {
                assertTrue(width > 1.0 && height > 1.0, "drawableSize must remain valid while GPU buffer is in flight")
            }

            // Unblock the GPU queue: completion handler must schedule the single deferred purge.
            gateEvent.signaledValue = 1uL
            waitUntil("Off-window resources and 1x1 drawableSize must purge once in-flight GPU work completes") {
                val shrunk = layer.drawableSize.useContents { width <= 1.0 && height <= 1.0 }
                shrunk && !view.redrawer.hasGpuContext && view.redrawer.resourceReleaseCount == 1
            }

            // Reattach to window: view must restore full drawableSize and render cleanly.
            hostView.addSubview(view)
            view.redrawer.render(waitUntilCompletion = true)
            assertTrue(view.redrawer.hasGpuContext, "Reattached view must recreate GpuContext")
            layer.drawableSize.useContents {
                assertTrue(width > 1.0 && height > 1.0, "Reattached view must restore full drawableSize")
            }
        } finally {
            gateEvent.signaledValue = 1uL
            CachedMetalCommandQueue.release(sharedQueue)
            view.removeFromSuperview()
            view.dispose()
        }
    }
}

private fun UIView.findHybridMetalView(): HybridMetalView? =
    this as? HybridMetalView
        ?: subviews.firstNotNullOfOrNull { (it as UIView).findHybridMetalView() }

private fun UIView.findComposeContainerView(): ComposeContainerView? =
    this as? ComposeContainerView
        ?: subviews.firstNotNullOfOrNull { (it as UIView).findComposeContainerView() }
