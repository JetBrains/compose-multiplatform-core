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

package androidx.compose.ui.layers

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.background
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.captureScreenshot
import androidx.compose.ui.test.findLayersViewController
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.forEachPixelInRect
import androidx.compose.ui.test.utils.forEachSampledPixel
import androidx.compose.ui.uikit.utils.CMPMetalLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.HybridMetalView
import androidx.compose.ui.window.MetalRenderingMode
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.metalRenderingModeOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.Foundation.NSNotificationCenter
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

class LayersRenderingTest {
    @Test
    fun testPopupDoesNotDrawAtOriginBeforeParentAnchor() = runUIKitInstrumentedTest {
        val popupSize = 20.dp
        var showPopup by mutableStateOf(false)
        var captureNextParentDraw by mutableStateOf(false)
        var firstPopupFrame: UIImage? = null
        var popupContentPlaced by mutableStateOf(false)

        setContent {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Blue)
                    .drawBehind {
                        if (captureNextParentDraw) {
                            dispatch_async(dispatch_get_main_queue()) {
                                firstPopupFrame = captureScreenshot()
                            }
                            captureNextParentDraw = false
                        }
                    }
            )
            if (showPopup) {
                Popup(
                    alignment = Alignment.Center,
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    Box(
                        Modifier
                            .size(popupSize)
                            .background(Color.Red)
                            .onPlaced { popupContentPlaced = true }
                    )
                }
            }
        }

        fun popupBoundsAt(origin: DpOffset) = with(density) {
            DpRect(origin = origin, size = DpSize(popupSize, popupSize)).toRect().roundToIntRect()
        }
        val originPopupBounds = popupBoundsAt(DpOffset.Zero)
        val expectedPopupBounds = popupBoundsAt(
            DpOffset(
                x = (screenSize.width - popupSize) / 2,
                y = (screenSize.height - popupSize) / 2,
            )
        )

        captureNextParentDraw = true
        showPopup = true
        waitUntil("First popup frame should be captured") { firstPopupFrame != null }

        val firstFrame = firstPopupFrame!!
        firstFrame.forEachPixelInRect(originPopupBounds, step = 4) { _, _, color ->
            assertEquals(Color.Blue, color, "Popup content appeared at origin before its anchor was available")
        }
        firstFrame.forEachPixelInRect(expectedPopupBounds, step = 4) { _, _, color ->
            assertEquals(Color.Blue, color, "Popup content appeared before its anchor was available")
        }
        firstFrame.forEachSampledPixel(maxSamples = FullScreenSamples) { _, _, color ->
            assertEquals(Color.Blue, color, "Popup content appeared before its anchor was available")
        }

        waitUntil("Popup content should be placed") { popupContentPlaced }
        waitForIdle()
        val settledPopupFrame = assertNotNull(captureScreenshot())
        settledPopupFrame.forEachPixelInRect(expectedPopupBounds, step = 4) { _, _, color ->
            assertEquals(Color.Red, color, "Popup content was not drawn at its expected position")
        }
    }

    @Test
    fun testLayerContentAfterParentAnchorIsAvailable() = runUIKitInstrumentedTest {
        var showRed by mutableStateOf(false)
        var showGreen by mutableStateOf(false)
        var popupContentPlaced by mutableStateOf(false)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.Blue))
            if (showRed) {
                Popup(
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false)
                ) {
                    DisposableEffect(Unit) {
                        onDispose { popupContentPlaced = false }
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Red)
                            .onPlaced { popupContentPlaced = true }
                    )
                }
            }
            if (showGreen) {
                Popup(
                    onDismissRequest = {},
                    properties = PopupProperties(usePlatformInsets = false)
                ) {
                    DisposableEffect(Unit) {
                        onDispose { popupContentPlaced = false }
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Green)
                            .onPlaced { popupContentPlaced = true }
                    )
                }
            }
        }

        fun assertFrameColor(expectedColor: Color) {
            waitForIdle()
            assertNotNull(captureScreenshot()).forEachSampledPixel(
                maxSamples = FullScreenSamples
            ) { x, y, actualColor ->
                if (actualColor != expectedColor) {
                    fail("Expected to draw $expectedColor background, but was $actualColor at $x, $y")
                }
            }
        }

        fun awaitPopupContentPlacement() {
            waitUntil("Popup content should be placed") { popupContentPlaced }
            waitForIdle()
        }

        fun awaitPopupContentDisposal() {
            waitUntil("Popup content should be disposed") { !popupContentPlaced }
            waitForIdle()
        }

        // IosComposeSceneLayer owns a separate ComposeScene. Its first layout is not ordered
        // after the parent scene's onPlaced callback, so this test only asserts the result once
        // UIKit has processed both scenes, rather than requiring the popup in a particular frame.
        showRed = true
        awaitPopupContentPlacement()
        assertFrameColor(Color.Red)

        showRed = false
        awaitPopupContentDisposal()
        assertFrameColor(Color.Blue)

        showGreen = true
        awaitPopupContentPlacement()
        assertFrameColor(Color.Green)

        showGreen = false
        awaitPopupContentDisposal()
        assertFrameColor(Color.Blue)
    }

    @Test
    fun testRemovingTopPopupWithSiblingDoesNotLeaveStaleContent() = runUIKitInstrumentedTest {
        val popupSize = 2.dp
        var showRedPopup by mutableStateOf(true)
        fun popupBoundsAt(y: Dp) = with(density) {
            DpRect(
                origin = DpOffset(x = 0.dp, y = y),
                size = DpSize(popupSize, popupSize),
            ).toRect().roundToIntRect()
        }
        val redPopup = ExpectedColorRect(popupBoundsAt(0.dp), Color.Red)
        val bluePopup = ExpectedColorRect(popupBoundsAt(popupSize), Color.Blue)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            Popup(
                alignment = Alignment.TopStart,
                offset = bluePopup.bounds.topLeft,
                properties = PopupProperties(usePlatformInsets = false),
            ) {
                Box(Modifier.size(popupSize).background(Color.Blue))
            }
            if (showRedPopup) {
                Popup(
                    alignment = Alignment.TopStart,
                    offset = redPopup.bounds.topLeft,
                    properties = PopupProperties(usePlatformInsets = false),
                ) {
                    Box(Modifier.size(popupSize).background(Color.Red))
                }
            }
        }

        waitForIdle()
        assertTrue(screenshotMatches(listOf(redPopup, bluePopup)))

        showRedPopup = false
        waitForIdle()
        assertTrue(screenshotMatches(listOf(bluePopup)))
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testDialogDrawsAfterMemoryWarningReleasedLayersView() =
        verifyDialogDrawsAfterMemoryWarningReleasedLayersView(expectHybridView = false)

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testDialogDrawsAfterMemoryWarningReleasedHybridLayersView() {
        val previousMode = metalRenderingModeOverride
        metalRenderingModeOverride = MetalRenderingMode.Hybrid
        try {
            verifyDialogDrawsAfterMemoryWarningReleasedLayersView(expectHybridView = true)
        } finally {
            metalRenderingModeOverride = previousMode
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun verifyDialogDrawsAfterMemoryWarningReleasedLayersView(
        expectHybridView: Boolean,
    ) = runUIKitInstrumentedTest {
        var showDialog by mutableStateOf(true)

        setContent {
            Box(Modifier.fillMaxSize().background(Color.Blue))
            if (showDialog) {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        usePlatformInsets = false,
                        scrimColor = Color.Transparent,
                    )
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Red))
                }
            }
        }
        waitForIdle()

        val metalView = appDelegate.findLayersViewController().metalView
        val metalLayer = metalView.view.layer
        if (metalLayer is CMPMetalLayer && !expectHybridView) {
            val drawablesGeneration = metalLayer.drawablesGeneration

            showDialog = false
            waitUntil("Layers view should drain its drawables") {
                metalLayer.drawablesGeneration > drawablesGeneration
            }

            val drainedGeneration = metalLayer.drawablesGeneration
            NSNotificationCenter.defaultCenter.postNotificationName(
                UIApplicationDidReceiveMemoryWarningNotification,
                `object` = null
            )
            assertTrue(
                metalLayer.drawablesGeneration > drainedGeneration,
                "Layers view should release its rendering resources on a memory warning"
            )
        } else {
            val hybridView = metalView.view as? HybridMetalView
            if (expectHybridView) {
                assertNotNull(hybridView, "Expected HybridMetalView when Hybrid mode is active")
            }
            if (hybridView != null) {
                val redrawer = hybridView.redrawer
                assertTrue(redrawer.hasGpuContext, "Visible dialog should have a GPU context")
                val initialReleases = redrawer.resourceReleaseCount

                showDialog = false
                waitUntil("Layers view should detach from window") {
                    hybridView.window == null
                }

                NSNotificationCenter.defaultCenter.postNotificationName(
                    UIApplicationDidReceiveMemoryWarningNotification,
                    `object` = null
                )
                assertTrue(
                    redrawer.resourceReleaseCount > initialReleases && !redrawer.hasGpuContext,
                    "Layers view should release its rendering resources on a memory warning"
                )
                (hybridView.layer as CAMetalLayer).drawableSize.useContents {
                    assertTrue(
                        width <= 1.0 && height <= 1.0,
                        "Off-window memory warning should shrink CAMetalLayer drawableSize to <=1x1, got ${width}x${height}"
                    )
                }
            } else {
                showDialog = false
                waitForIdle()
                NSNotificationCenter.defaultCenter.postNotificationName(
                    UIApplicationDidReceiveMemoryWarningNotification,
                    `object` = null
                )
            }
        }

        showDialog = true
        waitForIdle()
        (metalView.view as? HybridMetalView)?.let { hybridView ->
            assertTrue(hybridView.redrawer.hasGpuContext, "Reopened dialog should recreate GPU context")
        }
        assertNotNull(captureScreenshot()).forEachSampledPixel(
            maxSamples = FullScreenSamples
        ) { x, y, actualColor ->
            if (actualColor != Color.Red) {
                fail("Dialog was not drawn after the memory warning, but was $actualColor at $x, $y")
            }
        }
    }
}

private fun UIKitInstrumentedTest.screenshotMatches(
    expectedColorRects: List<ExpectedColorRect>,
    backgroundColor: Color = Color.White,
) = assertNotNull(captureScreenshot()).matchesColorLayout(backgroundColor, expectedColorRects)

private data class ExpectedColorRect(
    val bounds: IntRect,
    val color: Color,
)

/**
 * Checks every pixel around [expectedColorRects] and samples the rest of the image, since the
 * content outside of the expected rects is expected to be a solid [backgroundColor].
 */
@OptIn(ExperimentalForeignApi::class)
private fun UIImage.matchesColorLayout(
    backgroundColor: Color,
    expectedColorRects: List<ExpectedColorRect>,
): Boolean {
    var matches = true
    val onPixel = { x: Int, y: Int, actualColor: Color ->
        val expectedColor = expectedColorRects.firstOrNull {
            x in it.bounds.left until it.bounds.right &&
                y in it.bounds.top until it.bounds.bottom
        }?.color ?: backgroundColor
        if (actualColor != expectedColor) matches = false
    }
    val bounds = expectedColorRects.map { it.bounds }
    val margin = bounds.maxOf { maxOf(it.width, it.height) }
    val imageBounds = IntRect(
        left = 0,
        top = 0,
        right = CGImageGetWidth(CGImage).toInt(),
        bottom = CGImageGetHeight(CGImage).toInt()
    )
    val checkedBounds = IntRect(
        left = bounds.minOf { it.left },
        top = bounds.minOf { it.top },
        right = bounds.maxOf { it.right },
        bottom = bounds.maxOf { it.bottom },
    ).inflate(margin).intersect(imageBounds)
    forEachPixelInRect(checkedBounds, onPixel = onPixel)
    forEachSampledPixel(maxSamples = FullScreenSamples, onPixel = onPixel)
    return matches
}

/**
 * The number of pixels sampled across the whole screenshot when it is expected to be filled with
 * a solid color, apart from the explicitly checked regions.
 */
private const val FullScreenSamples = 4096
