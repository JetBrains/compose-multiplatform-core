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

package androidx.compose.ui.layers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.scene.ComposeHostingViewController
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.captureScreenshot
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.forEachPixel
import androidx.compose.ui.uikit.LocalUIViewController
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitViewController
import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.fail
import platform.UIKit.UIColor
import platform.UIKit.UIModalPresentationFullScreen
import platform.UIKit.UIViewController

class ComposeLayersViewControllerTest {
    @Test
    fun testFullScreenPopupFromModalCoversScreenAndIsClickable() = runUIKitInstrumentedTest(
        params = listOf(true, false)
    ) { animated ->
        setContent { Box(Modifier.fillMaxSize()) }

        var clickCount = 0
        val showPopup = mutableStateOf(!animated)

        val modalVC = ComposeUIViewController(configure = {
            enforceStrictPlistSanityCheck = false
        }) {
            if (showPopup.value) {
                Popup(
                    properties = PopupProperties(
                        focusable = true,
                        usePlatformDefaultWidth = false,
                        usePlatformInsets = false
                    )
                ) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Red).clickable {
                        clickCount++
                    })
                }
            }
        }

        var presented = false
        viewController.presentViewController(modalVC, animated = animated) { presented = true }
        waitUntil { presented }

        showPopup.value = true

        waitForIdle()
        waitUntil { !(modalVC as ComposeHostingViewController).hasInvalidations() }

        val message = "Expected to draw ${Color.Red} background"
        captureScreenshot()!!.forEachPixel(step = 4) { _, _, actualColor ->
            assertEquals(Color.Red, actualColor, message)
        }

        tap(screenSize.center)
        waitForIdle()
        waitUntil { !(modalVC as ComposeHostingViewController).hasInvalidations() }
        assertEquals(1, clickCount)
    }

    @Test
    fun testPopupPresentsModalViewController() = runUIKitInstrumentedTest(
        params = listOf(true, false)
    ) { animated ->
        var clickCount = 0
        var presented = false

        val modalVC = ComposeUIViewController(configure = {
            enforceStrictPlistSanityCheck = false
        }) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Cyan).clickable { clickCount++ })
        }

        val showPopup = mutableStateOf(!animated)

        setContent {
            if (showPopup.value) {
                Popup(properties = PopupProperties(focusable = true)) {
                    val currentVC = LocalUIViewController.current
                    LaunchedEffect(Unit) {
                        currentVC.presentViewController(modalVC, animated = animated) {
                            presented = true
                        }
                    }
                    Box(Modifier.fillMaxSize().background(Color.Gray))
                }
            }
        }

        showPopup.value = true
        waitUntil { presented }
        assertNotNull(modalVC.view.window)

        tap(screenSize.center)
        waitForIdle()
        waitUntil { !(modalVC as ComposeHostingViewController).hasInvalidations() }
        assertEquals(1, clickCount)
    }

    @Test
    fun testDialogWithUIKitViewControllerCallsLifecycleMethods() = runUIKitInstrumentedTest {
        val trackingVC = LifecycleTrackingViewController()
        var showDialog by mutableStateOf(true)

        setContent {
            if (showDialog) {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    UIKitViewController(
                        factory = { trackingVC },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        waitForIdle()
        assertEquals(1, trackingVC.viewDidLoadCount)
        assertEquals(1, trackingVC.viewWillAppearCount)
        assertEquals(1, trackingVC.viewDidAppearCount)
        assertEquals(0, trackingVC.viewWillDisappearCount)
        assertEquals(0, trackingVC.viewDidDisappearCount)

        showDialog = false
        waitForIdle()
        assertEquals(1, trackingVC.viewDidLoadCount)
        assertEquals(1, trackingVC.viewWillAppearCount)
        assertEquals(1, trackingVC.viewDidAppearCount)
        assertEquals(1, trackingVC.viewWillDisappearCount)
        assertEquals(1, trackingVC.viewDidDisappearCount)
    }

    @Test
    fun testDialogRemovedBeforeFirstLayoutDoesNotBlockNextDialog() {
        // ComposeHostingView disposes its scene when it leaves the window, so only the
        // view controller keeps the Dialog in the composition while a full-screen cover is shown.
        for (animateTransition in listOf(true, false)) {
            runUIKitInstrumentedTest(useHostingView = false) {
                var showDialog by mutableStateOf(false)
                var isDialogInComposition = false
                var isDialogContentComposed = false

                setContent {
                    Box(Modifier.fillMaxSize())
                    if (showDialog) {
                        Dialog(
                            onDismissRequest = {},
                            properties = DialogProperties(animateTransition = animateTransition)
                        ) {
                            DisposableEffect(Unit) {
                                isDialogContentComposed = true
                                onDispose { isDialogContentComposed = false }
                            }
                            Box(Modifier.size(100.dp))
                        }
                        DisposableEffect(Unit) {
                            isDialogInComposition = true
                            onDispose { isDialogInComposition = false }
                        }
                    }
                }

                // A full-screen cover takes the Compose views out of the window: a Dialog shown
                // now cannot be laid out, so its content is not composed yet.
                val cover = UIViewController().apply {
                    modalPresentationStyle = UIModalPresentationFullScreen
                }
                var isCoverPresented = false
                viewController.presentViewController(cover, animated = false) {
                    isCoverPresented = true
                }
                waitUntil { isCoverPresented }

                showDialog = true
                waitUntil { isDialogInComposition }
                assertFalse(isDialogContentComposed, "The Dialog was laid out under the cover")
                showDialog = false
                waitUntil { !isDialogInComposition }

                var isCoverDismissed = false
                viewController.dismissViewControllerAnimated(false) { isCoverDismissed = true }
                waitUntil { isCoverDismissed }

                showDialog = true
                waitUntil(
                    conditionDescription = "The Dialog is open, but its content was never composed"
                ) { isDialogContentComposed }

                showDialog = false
                waitForIdle()
            }
        }
    }

    @Test
    fun testPopupIsVisibleAfterDismissingViewControllerPresentedFromPopup() =
        runUIKitInstrumentedTest(params = listOf(true, false)) { animated ->
            var popupViewController: UIViewController? = null

            setContent {
                Popup(
                    properties = PopupProperties(
                        usePlatformDefaultWidth = false,
                        usePlatformInsets = false
                    )
                ) {
                    popupViewController = LocalUIViewController.current
                    Box(Modifier.fillMaxSize().background(Color.Red))
                }
            }
            waitForIdle()
            assertScreenColor(Color.Red)

            presentAndDismissViewController(
                presenter = assertNotNull(popupViewController),
                animated = animated
            )
            assertScreenColor(Color.Red)
        }

    @Test
    fun testPopupIsVisibleAfterDismissingViewControllerPresentedFromRootScene() =
        runUIKitInstrumentedTest(params = listOf(true, false)) { animated ->
            var rootViewController: UIViewController? = null

            setContent {
                rootViewController = LocalUIViewController.current
                Popup(
                    properties = PopupProperties(
                        usePlatformDefaultWidth = false,
                        usePlatformInsets = false
                    )
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Red))
                }
            }
            waitForIdle()
            assertScreenColor(Color.Red)

            presentAndDismissViewController(
                presenter = assertNotNull(rootViewController),
                animated = animated
            )
            assertScreenColor(Color.Red)
        }

    private fun UIKitInstrumentedTest.presentAndDismissViewController(
        presenter: UIViewController,
        animated: Boolean
    ) {
        val orangeViewController = OverlayViewController()

        var presented = false
        presenter.presentViewController(orangeViewController, animated = animated) {
            presented = true
        }
        waitUntil("Orange view controller should be presented") { presented }
        waitForIdle()
        assertScreenColor(Color.Blue)

        var dismissed = false
        orangeViewController.dismissViewControllerAnimated(animated) { dismissed = true }
        waitUntil("Orange view controller should be dismissed") { dismissed }
        waitForIdle()
    }

    private fun UIKitInstrumentedTest.assertScreenColor(expectedColor: Color) {
        assertNotNull(captureScreenshot()).forEachPixel(step = 4) { x, y, actualColor ->
            if (actualColor != expectedColor) {
                fail("Expected to draw $expectedColor, but was $actualColor at $x, $y")
            }
        }
    }
}

private class OverlayViewController : UIViewController(nibName = null, bundle = null) {
    init {
        modalPresentationStyle = UIModalPresentationFullScreen
    }

    override fun viewDidLoad() {
        super.viewDidLoad()

        view.backgroundColor = UIColor.blueColor()
    }
}

private class LifecycleTrackingViewController : UIViewController(nibName = null, bundle = null) {
    var viewDidLoadCount = 0
    var viewWillAppearCount = 0
    var viewDidAppearCount = 0
    var viewWillDisappearCount = 0
    var viewDidDisappearCount = 0

    override fun viewDidLoad() {
        super.viewDidLoad()

        viewDidLoadCount++
    }

    override fun viewWillAppear(animated: Boolean) {
        super.viewWillAppear(animated)

        viewWillAppearCount++
    }

    override fun viewDidAppear(animated: Boolean) {
        super.viewDidAppear(animated)

        viewDidAppearCount++
    }

    override fun viewWillDisappear(animated: Boolean) {
        super.viewWillDisappear(animated)

        viewWillDisappearCount++
    }

    override fun viewDidDisappear(animated: Boolean) {
        super.viewDidDisappear(animated)

        viewDidDisappearCount++
    }
}
