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

package androidx.compose.ui.keyboard

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.UIKitInstrumentedTest
import androidx.compose.ui.test.findNodeWithTag
import androidx.compose.ui.test.rememberFocusedBottomSheetState
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.dpRectInWindow
import androidx.compose.ui.test.utils.forEachWithPrevious
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.KeyboardVisibilityListener
import androidx.compose.ui.window.KeyboardVisibilitySubscriber
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRect
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSValue
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortrait
import platform.UIKit.UIKeyboardAnimationDurationUserInfoKey
import platform.UIKit.UIKeyboardFrameEndUserInfoKey
import platform.UIKit.UIKeyboardWillChangeFrameNotification
import platform.UIKit.UIKeyboardWillHideNotification
import platform.UIKit.valueWithCGRect
import platform.UIKit.UIView
import platform.UIKit.UIViewAnimationOptions

@Suppress("unused")
internal class KeyboardInsetsInHostingViewTest : KeyboardInsetsTest(
    runUIKitInstrumentedTest = { runUIKitInstrumentedTest(useHostingView = true, it) }
)

@Suppress("unused")
internal class KeyboardInsetsInHostingViewControllerTest : KeyboardInsetsTest(
    runUIKitInstrumentedTest = { runUIKitInstrumentedTest(useHostingView = false, it) }
)

/**
 * Rotation-related keyboard tests. Kept out of [KeyboardInsetsTest] so that the test runs both
 * container variants within a single test case.
 */
internal class KeyboardInsetsRotationTest {
    @Test
    fun testFocusableAboveKeyboardSurvivesRotation() = runUIKitInstrumentedTest {
        var isFocused = false
        var textFieldRectInWindow: DpRect? = null

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            val focusManager = LocalFocusManager.current
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { focusManager.clearFocus(force = true) }
                    }
            ) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 50.dp)
                        .onFocusChanged { isFocused = it.isFocused }
                        .onGloballyPositioned {
                            textFieldRectInWindow = it.boundsInWindow().toDpRect(density)
                        }
                        .testTag("TextField")
                )
            }
        }

        fun tapTextField() {
            findNodeWithTag("TextField").tap()
            waitForIdle()
        }

        // Any tap outside the text field is handled by the box behind it and clears the focus.
        fun tapOutsideTextField() {
            tap(DpOffset(screenSize.width / 2, screenSize.height / 4))
            waitForIdle()
            waitUntil("Keyboard must be hidden after the focus is cleared") {
                keyboardHeight == 0.dp
            }
        }

        fun assertFocusedAboveKeyboard(step: String) {
            waitUntil("Text field must be focused and offset above the keyboard $step") {
                isFocused && textFieldRectInWindow?.bottom == screenSize.height - keyboardHeight
            }
        }

        // iPadOS 27.2 can dismiss the keyboard during a rotation while preserving the first
        // responder. Keyboard geometry is system-controlled at that point, so the invariant under
        // test is that Compose focus survives the rotation.
        fun assertFocusedAfterRotation(step: String) {
            waitUntil("Text field must remain focused after rotation $step") {
                isFocused
            }
        }

        tapTextField()
        assertFocusedAboveKeyboard("after tapping it")

        rotateTo(UIInterfaceOrientationLandscapeRight)
        assertFocusedAfterRotation("after rotating to landscape")

        tapOutsideTextField()
        assertFalse(isFocused, "Focus must be cleared by a tap outside the text field in landscape")

        tapTextField()
        assertFocusedAfterRotation("after refocusing it in landscape")

        rotateTo(UIInterfaceOrientationPortrait)
        assertFocusedAfterRotation("after rotating back to portrait")

        tapOutsideTextField()
        assertFalse(
            isFocused,
            "Focus must be cleared by a tap outside the text field after rotating back"
        )
    }
}

internal abstract class KeyboardInsetsTest(
    private val runUIKitInstrumentedTest: (UIKitInstrumentedTest.() -> Unit) -> Unit
) {
    @Test
    fun testImePaddingReturnsBottomContentToScreenAfterKeyboardHides() = runUIKitInstrumentedTest {
        var focusManager: FocusManager? = null
        var bottomContentRect: DpRect? = null

        setContent {
            focusManager = LocalFocusManager.current
            Column(Modifier.fillMaxSize().imePadding()) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.testTag("TextField"),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "bottom content",
                    modifier = Modifier.onGloballyPositioned {
                        bottomContentRect = it.boundsInWindow().toDpRect(density)
                    },
                )
            }
        }

        findNodeWithTag("TextField").tap()
        waitUntil("Keyboard must be shown and the bottom content must move above it") {
            keyboardHeight > 0.dp &&
                bottomContentRect?.bottom == screenSize.height - keyboardHeight
        }

        focusManager?.clearFocus()
        waitUntil("Bottom content must return to the screen edge after the keyboard hides") {
            keyboardHeight == 0.dp && bottomContentRect?.bottom == screenSize.height
        }
    }

    @Test
    fun testImePaddingReturnsBottomContentToScreenForFloatingKeyboard() = runUIKitInstrumentedTest {
        var bottomContentRect: DpRect? = null

        setContent {
            Column(Modifier.fillMaxSize().imePadding()) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "bottom content",
                    modifier = Modifier.onGloballyPositioned {
                        bottomContentRect = it.boundsInWindow().toDpRect(density)
                    },
                )
            }
        }

        val screenWidth = screenSize.width.value.toDouble()
        val screenHeight = screenSize.height.value.toDouble()
        val keyboardHeight = 400.0
        val floatingKeyboardWidth = 334.0
        val floatingKeyboardHeight = 289.5
        val floatingKeyboardTopOffsetFromScreenBottom = 500.0

        try {
            postKeyboardFrame(
                CGRectMake(
                    0.0,
                    screenHeight - keyboardHeight,
                    screenWidth,
                    keyboardHeight,
                )
            )
            waitUntil("Docked keyboard must move the bottom content above it") {
                bottomContentRect?.bottom == screenSize.height - keyboardHeight.dp
            }

            postKeyboardFrame(
                CGRectMake(
                    screenWidth - floatingKeyboardWidth,
                    screenHeight - floatingKeyboardTopOffsetFromScreenBottom,
                    floatingKeyboardWidth,
                    floatingKeyboardHeight,
                )
            )
            waitUntil("Floating keyboard must not leave a bottom inset") {
                bottomContentRect?.bottom == screenSize.height
            }
        } finally {
            NSNotificationCenter.defaultCenter.postNotificationName(
                aName = UIKeyboardWillHideNotification,
                `object` = null,
            )
            waitForIdle()
        }
    }

    @Test
    fun testImePaddingKeepsAnimatingWhenKeyboardHidesAfterFrameChange() = runUIKitInstrumentedTest {
        var bottomContentRect: DpRect? = null

        animationSpeed = UIKitInstrumentedTest.RealAnimationSpeed

        setContent {
            Column(Modifier.fillMaxSize().imePadding()) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = "bottom content",
                    modifier = Modifier.onGloballyPositioned {
                        bottomContentRect = it.boundsInWindow().toDpRect(density)
                    },
                )
            }
        }

        val screenWidth = screenSize.width.value.toDouble()
        val screenHeight = screenSize.height.value.toDouble()
        val keyboardHeight = 400.0
        val shortcutBarHeight = 70.0
        val animationDuration = 2.0
        val keyboardBottom = screenSize.height - keyboardHeight.dp
        val shortcutBarBottom = screenSize.height - shortcutBarHeight.dp

        try {
            postKeyboardFrame(
                frame = CGRectMake(0.0, screenHeight - keyboardHeight, screenWidth, keyboardHeight),
            )
            waitUntil("Keyboard must move the bottom content above it") {
                bottomContentRect?.bottom == keyboardBottom
            }

            postKeyboardFrame(
                frame = CGRectMake(0.0, screenHeight - shortcutBarHeight, screenWidth, shortcutBarHeight),
                duration = animationDuration,
            )
            waitUntil("Content must start following the keyboard to the shortcut bar") {
                bottomContentRect?.bottom?.let {
                    it > keyboardBottom + 20.dp && it < shortcutBarBottom - 20.dp
                } == true
            }
            val bottomBeforeHide = checkNotNull(bottomContentRect).bottom

            postKeyboardWillHide(duration = animationDuration)
            waitUntil("Content must continue moving after the keyboard starts hiding") {
                bottomContentRect?.bottom != bottomBeforeHide
            }
            assertTrue(
                actual = checkNotNull(bottomContentRect).bottom < shortcutBarBottom - 20.dp,
                message = "Content must not jump to the shortcut bar position when the hide animation starts",
            )
        } finally {
            postKeyboardWillHide()
            waitForIdle()
        }
    }

    @Test
    fun testImePaddingInsetsAnimationFrames_FocusAboveKeyboard() = runUIKitInstrumentedTest {
        val contentFrames = mutableListOf<DpRect>()
        var lastContentFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)
        var focusManager: FocusManager? = null
        val focusRequester = FocusRequester()

        animationSpeed = UIKitInstrumentedTest.IncreasedAnimationSpeed

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            focusManager = LocalFocusManager.current
            Box(
                Modifier
                    .fillMaxSize()
                    .imePadding()
                    .onGloballyPositioned { coordinates ->
                        // Since you can have multiple layouts per render cycle, remember the last
                        // one and add it for further analysis during the render phase.
                        lastContentFrame = coordinates.boundsInWindow().toDpRect(density)
                    }
                    .drawWithContent {
                        contentFrames.add(lastContentFrame)
                        drawContent()
                    }
            ) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .align(Alignment.BottomCenter)
                )
            }
        }

        val screenRect = DpRect(origin = DpOffset.Zero, size = screenSize)

        assertEquals(screenRect, contentFrames.last())
        assertTrue(contentFrames.all { it == screenRect })

        // Show keyboard with animation
        focusRequester.requestFocus()
        contentFrames.clear()
        waitForIdle()

        val visibleRect = DpRect(
            left = 0.dp,
            top = 0.dp,
            right = screenSize.width,
            bottom = screenSize.height - keyboardHeight
        )

        assertKeyboardAnimationSampled(contentFrames, isShowing = true)
        assertEquals(visibleRect, contentFrames.last(), "")
        contentFrames.forEach {
            assertEquals(0.dp, it.top, "Content must be top-aligned")
        }

        // Hide keyboard with animation
        focusManager?.clearFocus()
        contentFrames.clear()
        waitForIdle()

        assertKeyboardAnimationSampled(contentFrames, isShowing = false)
        assertEquals(screenRect, contentFrames.last())
        contentFrames.forEach {
            assertEquals(0.dp, it.top, "Content must be top-aligned")
        }
    }

    private fun assertKeyboardAnimationSampled(
        contentFrames: List<DpRect>,
        isShowing: Boolean
    ) {
        assertTrue(contentFrames.isNotEmpty(), "Keyboard animation should be sampled")
        val firstBottom = contentFrames.first().bottom
        val lastBottom = contentFrames.last().bottom
        val animationIsSampled = if (isShowing) firstBottom > lastBottom else firstBottom < lastBottom
        assertTrue(
            actual = animationIsSampled,
            message = "Keyboard ${if (isShowing) "show" else "hide"} animation should be sampled before it settles"
        )
        contentFrames.forEachWithPrevious { previousFrame, nextFrame ->
            val bottomMovesCorrectly = if (isShowing) {
                nextFrame.bottom <= previousFrame.bottom
            } else {
                nextFrame.bottom >= previousFrame.bottom
            }
            val sizeChangesCorrectly = if (isShowing) {
                nextFrame.height <= previousFrame.height
            } else {
                nextFrame.height >= previousFrame.height
            }
            assertTrue(
                actual = bottomMovesCorrectly,
                message = "Content must ${if (isShowing) "shrink up" else "expand down"} on every frame: " +
                    "previous=${previousFrame.bottom}, next=${nextFrame.bottom}"
            )
            assertTrue(
                actual = sizeChangesCorrectly,
                message = "Content size must ${if (isShowing) "decrease" else "increase"} on every frame: " +
                    "previous=${previousFrame.height}, next=${nextFrame.height}"
            )
        }
    }

    private fun UIKitInstrumentedTest.warmUpKeyboardTransition(
        focusRequester: FocusRequester,
        focusManager: FocusManager
    ) {
        focusRequester.requestFocus()
        waitUntil("Keyboard must be shown before measuring its animation") {
            keyboardHeight != 0.dp
        }
        waitForIdle()
        focusManager.clearFocus()
        waitUntil("Keyboard must be hidden before measuring its animation") {
            keyboardHeight == 0.dp
        }
        waitForIdle()
    }

    private fun postKeyboardFrame(frame: CValue<CGRect>, duration: Double = 0.0) {
        NSNotificationCenter.defaultCenter.postNotificationName(
            aName = UIKeyboardWillChangeFrameNotification,
            `object` = null,
            userInfo = mapOf(
                UIKeyboardFrameEndUserInfoKey to NSValue.valueWithCGRect(frame),
                UIKeyboardAnimationDurationUserInfoKey to duration,
            ),
        )
    }

    private fun postKeyboardWillHide(duration: Double = 0.0) {
        NSNotificationCenter.defaultCenter.postNotificationName(
            aName = UIKeyboardWillHideNotification,
            `object` = null,
            userInfo = mapOf(UIKeyboardAnimationDurationUserInfoKey to duration),
        )
    }

    @Test
    fun testImePaddingInsetsAnimationFrames_DoNothing() = runUIKitInstrumentedTest {
        val contentFrames = mutableListOf<DpRect>()
        var lastContentFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)
        var focusManager: FocusManager? = null
        val focusRequester = FocusRequester()

        animationSpeed = UIKitInstrumentedTest.IncreasedAnimationSpeed

        setContent({
            onFocusBehavior = OnFocusBehavior.DoNothing
        }) {
            focusManager = LocalFocusManager.current
            Box(
                Modifier
                    .fillMaxSize()
                    .imePadding()
                    .onGloballyPositioned { coordinates ->
                        // Since you can have multiple layouts per render cycle, remember the last
                        // one and add it for further analysis during the render phase.
                        lastContentFrame = coordinates.boundsInWindow().toDpRect(density)
                    }
                    .drawWithContent {
                        contentFrames.add(lastContentFrame)
                    }
            ) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .align(Alignment.BottomCenter)
                )
            }
        }

        val screenRect = DpRect(origin = DpOffset.Zero, size = screenSize)

        assertEquals(screenRect, contentFrames.last())
        assertTrue(contentFrames.all { it == screenRect })

        // iPadOS 27.2 can present the first keyboard transition without an animation. Warm the
        // keyboard up, then measure later transitions that UIKit reports as animated.
        warmUpKeyboardTransition(focusRequester, requireNotNull(focusManager))

        // Show keyboard with animation
        focusRequester.requestFocus()
        contentFrames.clear()
        waitForIdle()

        val visibleRect = DpRect(
            left = 0.dp,
            top = 0.dp,
            right = screenSize.width,
            bottom = screenSize.height - keyboardHeight
        )

        assertKeyboardAnimationSampled(contentFrames, isShowing = true)
        assertEquals(visibleRect, contentFrames.last(), "")
        contentFrames.forEach {
            assertEquals(0.dp, it.top, "Content must be top-aligned")
        }

        // Hide keyboard with animation
        focusManager?.clearFocus()
        contentFrames.clear()
        waitForIdle()

        assertKeyboardAnimationSampled(contentFrames, isShowing = false)
        assertEquals(screenRect, contentFrames.last())
        contentFrames.forEach {
            assertEquals(0.dp, it.top, "Content must be top-aligned")
        }
    }

    @Test
    fun testFocusableAboveKeyboardOffsetBehavior() = runUIKitInstrumentedTest {
        var textRectInWindow: DpRect? = null
        var textRectInRoot: DpRect? = null
        val bottomPadding = 100.dp
        val interopView = UIView()
        var focusManager: FocusManager? = null

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            focusManager = LocalFocusManager.current
            val focusRequester = remember { FocusRequester() }
            Box(Modifier.padding(bottom = bottomPadding)) {
                UIKitView(
                    factory = { interopView },
                    modifier = Modifier.fillMaxSize()
                )
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .align(Alignment.BottomCenter)
                        .onGloballyPositioned { coordinates ->
                            textRectInWindow = coordinates.boundsInWindow().toDpRect(density)
                            textRectInRoot = coordinates.boundsInRoot().toDpRect(density)
                        }
                )
            }

            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }

        assertEquals(screenSize.height - keyboardHeight, textRectInWindow?.bottom)
        assertEquals(screenSize.height - keyboardHeight, textRectInRoot?.bottom)
        assertEquals(screenSize.height - keyboardHeight, interopView.dpRectInWindow().bottom)

        focusManager?.clearFocus()
        waitForIdle()

        assertEquals(screenSize.height - bottomPadding, textRectInWindow?.bottom)
        assertEquals(screenSize.height - bottomPadding, textRectInRoot?.bottom)
        assertEquals(screenSize.height - bottomPadding, interopView.dpRectInWindow().bottom)
    }

    @Test
    fun testFocusableAboveKeyboardDoesNotOffsetWrapContentRoot() = runUIKitInstrumentedTest {
        var textRectInWindow: DpRect? = null

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            val focusRequester = remember { FocusRequester() }
            // The root content doesn't fill the screen and the text field is far above the keyboard.
            Column(Modifier.padding(top = 100.dp)) {
                BasicTextField(
                    state = rememberTextFieldState("Text"),
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onGloballyPositioned { coordinates ->
                            textRectInWindow = coordinates.boundsInWindow().toDpRect(density)
                        }
                )
            }

            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }

        assertTrue(keyboardHeight > 0.dp, "Keyboard must be shown")
        assertEquals(100.dp, textRectInWindow?.top, "Text field must not be offset")
    }

    @Test
    fun testFocusableAboveKeyboardRefocusBehavior() = runUIKitInstrumentedTest {
        var text1RectInWindow: DpRect? = null
        var text2RectInWindow: DpRect? = null
        var text3RectInWindow: DpRect? = null

        val focusRequester1 = FocusRequester()
        val focusRequester2 = FocusRequester()
        val focusRequester3 = FocusRequester()
        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            @Composable
            fun TestTextField(
                requester: FocusRequester,
                onPositionInWindowChanged: (DpRect) -> Unit
            ) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .focusRequester(requester)
                        .onGloballyPositioned {
                            onPositionInWindowChanged(it.boundsInWindow().toDpRect(density))
                        }
                )
            }

            Column(Modifier.fillMaxSize()) {
                Spacer(modifier = Modifier.weight(1f))
                TestTextField(focusRequester1) { text1RectInWindow = it }
                TestTextField(focusRequester2) { text2RectInWindow = it }
                TestTextField(focusRequester3) { text3RectInWindow = it }
            }

            LaunchedEffect(Unit) {
                focusRequester1.requestFocus()
            }
        }

        assertEquals(screenSize.height - keyboardHeight, text1RectInWindow?.bottom)
        assertNotEquals(screenSize.height - keyboardHeight, text2RectInWindow?.bottom)
        assertNotEquals(screenSize.height - keyboardHeight, text3RectInWindow?.bottom)

        focusRequester2.requestFocus()
        waitForIdle()

        assertNotEquals(screenSize.height - keyboardHeight, text1RectInWindow?.bottom)
        assertEquals(screenSize.height - keyboardHeight, text2RectInWindow?.bottom)
        assertNotEquals(screenSize.height - keyboardHeight, text3RectInWindow?.bottom)

        focusRequester3.requestFocus()
        waitForIdle()

        assertNotEquals(screenSize.height - keyboardHeight, text1RectInWindow?.bottom)
        assertNotEquals(screenSize.height - keyboardHeight, text2RectInWindow?.bottom)
        assertEquals(screenSize.height - keyboardHeight, text3RectInWindow?.bottom)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testRefocusByTapKeyboardSizeNotChanges() = runUIKitInstrumentedTest {
        val keyboardFrames = mutableListOf<DpRect>()
        val contentFrames = mutableListOf<DpRect>()
        val observer = object : KeyboardVisibilitySubscriber {
            override fun keyboardWillShow(
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
            }

            override fun keyboardWillHide(
                currentFrame: CValue<CGRect>,
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
            }

            override fun keyboardWillChangeFrame(
                currentFrame: CValue<CGRect>,
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
                keyboardFrames.add(targetFrame.toDpRect())
            }
        }
        KeyboardVisibilityListener.addSubscriber(observer)

        setContent {
            Column(modifier = Modifier.fillMaxSize().imePadding().onGloballyPositioned {
                contentFrames.add(it.boundsInRoot().toDpRect(density))
            }) {
                Spacer(Modifier.weight(1f))
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.testTag("TF1")
                )
                TextField(
                    state = rememberTextFieldState(),
                    modifier = Modifier.testTag("TF2")
                )
            }
        }

        findNodeWithTag("TF1").tap()
        waitForIdle()

        assertFalse(keyboardFrames.isEmpty(), "No keyboard frame changes detected")
        assertFalse(contentFrames.emptyOrAllEqual(), "No content size changes due to ime height changes detected")
        // Remove frame changes during the keyboard appearance
        keyboardFrames.clear()
        contentFrames.clear()

        // Switch between text fields
        findNodeWithTag("TF2").tap()
        waitForIdle()
        findNodeWithTag("TF1").tap()
        waitForIdle()
        KeyboardVisibilityListener.removeSubscriber(observer)

        // Verify that nor keyboard or content size changed and keyboard presents on the screen.
        assertTrue(keyboardFrames.emptyOrAllEqual())
        assertTrue(contentFrames.emptyOrAllEqual())
        assertNotEquals(0.dp, keyboardHeight)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testRefocusProgrammaticallyKeyboardSizeNotChanges() = runUIKitInstrumentedTest {
        val focusRequester1 = FocusRequester()
        val focusRequester2 = FocusRequester()
        val keyboardFrames = mutableListOf<DpRect>()
        val contentFrames = mutableListOf<DpRect>()
        val observer = object : KeyboardVisibilitySubscriber {
            override fun keyboardWillShow(
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
            }

            override fun keyboardWillHide(
                currentFrame: CValue<CGRect>,
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
            }

            override fun keyboardWillChangeFrame(
                currentFrame: CValue<CGRect>,
                targetFrame: CValue<CGRect>,
                duration: Double,
                animationOptions: UIViewAnimationOptions
            ) {
                keyboardFrames.add(targetFrame.toDpRect())
            }
        }
        KeyboardVisibilityListener.addSubscriber(observer)

        setContent {
            Column(modifier = Modifier.fillMaxSize().imePadding().onGloballyPositioned {
                contentFrames.add(it.boundsInRoot().toDpRect(density))
            }) {
                Spacer(Modifier.weight(1f))
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.focusRequester(focusRequester1)
                )
                TextField(
                    state = rememberTextFieldState(),
                    modifier = Modifier.focusRequester(focusRequester2)
                )
            }
        }

        focusRequester1.requestFocus()
        waitForIdle()

        assertFalse(keyboardFrames.isEmpty(), "No keyboard frame changes detected")
        assertFalse(contentFrames.emptyOrAllEqual(), "No content size changes due to ime height changes detected")
        // Remove frame changes during the keyboard appearance
        keyboardFrames.clear()
        contentFrames.clear()

        // Switch between text fields
        focusRequester2.requestFocus()
        waitForIdle()
        focusRequester1.requestFocus()
        waitForIdle()
        KeyboardVisibilityListener.removeSubscriber(observer)

        // Verify that nor keyboard or content size changed and keyboard presents on the screen.
        assertTrue(keyboardFrames.emptyOrAllEqual())
        assertTrue(contentFrames.emptyOrAllEqual())
        assertNotEquals(0.dp, keyboardHeight)
    }

    @Test
    fun testFocusableAboveKeyboardLargeTextField() = runUIKitInstrumentedTest {
        var lastTextFieldFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)
        val topOffset = 100.dp

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            val focusRequester = remember { FocusRequester() }
            @Suppress("DEPRECATION")
            BasicTextField(
                value = "test Focusable AboveKeyboard Large Text Field".repeat(200),
                onValueChange = {},
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .padding(top = topOffset)
                    .fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        lastTextFieldFrame = coordinates.boundsInWindow().toDpRect(density)
                    }
            )
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }

        val expectedTextField = DpRect(
            left = 0.dp,
            top = 0.dp,
            right = screenSize.width,
            bottom = screenSize.height - min(topOffset, keyboardHeight)
        )
        assertEquals(expectedTextField, lastTextFieldFrame)
    }

    @Test
    fun testFocusableAboveKeyboardWithIMEInsetsLargeTextField() = runUIKitInstrumentedTest {
        var lastTextFieldFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)
        val topOffset = 100.dp

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            val focusRequester = remember { FocusRequester() }
            @Suppress("DEPRECATION")
            BasicTextField(
                value = "test Focusable AboveKeyboard Large Text Field".repeat(200),
                onValueChange = {},
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .fillMaxSize()
                    .padding(top = topOffset)
                    .imePadding()
                    .onGloballyPositioned { coordinates ->
                        lastTextFieldFrame = coordinates.boundsInWindow().toDpRect(density)
                    }
            )
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }

        val expectedTextField = DpRect(
            left = 0.dp,
            top = topOffset,
            right = screenSize.width,
            bottom = screenSize.height - keyboardHeight
        )
        assertEquals(expectedTextField, lastTextFieldFrame)
    }

    @Test
    fun testFocusableAboveKeyboardWithIMEInsetsStaysAboveKeyboardDuringAnimation() = runUIKitInstrumentedTest {
        var textFieldBottom = Int.MIN_VALUE
        val drawnTextFieldFrames = mutableListOf<Pair<Int, Int>>()
        val focusRequester = FocusRequester()

        animationSpeed = UIKitInstrumentedTest.IncreasedAnimationSpeed

        var focusManager: FocusManager? = null
        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            focusManager = LocalFocusManager.current
            val imeInsets = WindowInsets.ime
            @Suppress("DEPRECATION")
            BasicTextField(
                value = "test Focusable AboveKeyboard Large Text Field".repeat(200),
                onValueChange = {},
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .fillMaxSize()
                    .imePadding()
                    .onGloballyPositioned { coordinates ->
                        textFieldBottom = coordinates.boundsInWindow().roundToIntRect().bottom
                    }
                    .drawWithContent {
                        val visibleBottom = screenSize.height.roundToPx() - imeInsets.getBottom(Density(density))
                        drawnTextFieldFrames += textFieldBottom to visibleBottom
                        drawContent()
                    }
            )
        }

        warmUpKeyboardTransition(focusRequester, requireNotNull(focusManager))

        drawnTextFieldFrames.clear()
        focusRequester.requestFocus()
        waitForIdle()

        assertTrue(
            drawnTextFieldFrames.isNotEmpty(),
            "Keyboard animation should be sampled"
        )
        assertTrue(
            actual = drawnTextFieldFrames.first().second > drawnTextFieldFrames.last().second,
            message = "Keyboard animation should be sampled before it settles"
        )
        drawnTextFieldFrames.forEachWithPrevious { previousFrame, nextFrame ->
            assertTrue(
                actual = nextFrame.second <= previousFrame.second,
                message = "Visible bottom must move upward on every frame: " +
                    "previous=${previousFrame.second}, next=${nextFrame.second}",
            )
        }

        assertEquals(
            expected = with(density) { (screenSize.height - keyboardHeight).roundToPx() },
            actual = drawnTextFieldFrames.last().second
        )

        drawnTextFieldFrames.forEach { frame ->
            assertTrue(
                actual = frame.first <= frame.second,
                "Focused field must be settled above the keyboard in every drawn frame: " +
                    "fieldBottom=${frame.first}, visibleBottom=${frame.second}",
            )
        }
    }

    @Test
    fun testFocusBehaviorDoNothingLargeTextField() = runUIKitInstrumentedTest {
        var lastTextFieldFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)

        setContent({
            onFocusBehavior = OnFocusBehavior.DoNothing
        }) {
            val focusRequester = remember { FocusRequester() }
            @Suppress("DEPRECATION")
            BasicTextField(
                value = "test Focusable AboveKeyboard Large Text Field".repeat(200),
                onValueChange = {},
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        lastTextFieldFrame = coordinates.boundsInWindow().toDpRect(density)
                    }
            )
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
        }

        val expectedTextField = DpRect(
            left = 0.dp,
            top = 0.dp,
            right = screenSize.width,
            bottom = screenSize.height
        )
        assertEquals(expectedTextField, lastTextFieldFrame)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun testFocusableAboveKeyboardInModalBottomSheet() = runUIKitInstrumentedTest {
        var lastTextFieldFrame = DpRect(DpOffset.Unspecified, DpSize.Unspecified)

        setContent({
            onFocusBehavior = OnFocusBehavior.FocusableAboveKeyboard
        }) {
            val (focusRequester, sheetState) = rememberFocusedBottomSheetState()
            ModalBottomSheet(
                onDismissRequest = {},
                sheetState = sheetState,
                contentWindowInsets = { WindowInsets.ime }
            ) {
                @Suppress("DEPRECATION")
                TextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onGloballyPositioned { coordinates ->
                            lastTextFieldFrame = coordinates.boundsInWindow().toDpRect(density)
                        }
                )
            }
            LaunchedEffect(sheetState.currentValue) {
                if (sheetState.currentValue == SheetValue.Expanded) {
                    focusRequester.requestFocus()
                }
            }
        }

        waitUntil("Bottom sheet text field must settle above the keyboard") {
            keyboardHeight > 0.dp && lastTextFieldFrame.bottom == screenSize.height - keyboardHeight
        }

        assertEquals(screenSize.height - keyboardHeight, lastTextFieldFrame.bottom)
    }

    @Test
    fun testInsetsInDialogWhenUseSoftwareKeyboardInsetEnabled() = runUIKitInstrumentedTest {
        var frame: DpRect? = null
        setContent {
            Dialog(
                onDismissRequest = {},
                properties = DialogProperties(
                    usePlatformInsets = false,
                    useSoftwareKeyboardInset = true,
                    usePlatformDefaultWidth = false
                ),
                content = {
                    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                        @Suppress("DEPRECATION")
                        BasicTextField(
                            value = "",
                            onValueChange = {},
                            modifier = Modifier.fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .onGloballyPositioned {
                                    frame = it.boundsInWindow().toDpRect(density)
                                }
                                .testTag("TextField")
                        )
                    }
                }
            )
        }

        findNodeWithTag("TextField").tap()
        waitForIdle()

        assertEquals(expected = frame?.bottom, actual = screenSize.height - keyboardHeight)
    }

    @Test
    fun testInsetsInDialogWhenUseSoftwareKeyboardInsetDisabled() = runUIKitInstrumentedTest {
        var frame: DpRect? = null
        setContent {
            Dialog(
                onDismissRequest = {},
                properties = DialogProperties(
                    usePlatformInsets = false,
                    useSoftwareKeyboardInset = false,
                    usePlatformDefaultWidth = false
                ),
                content = {
                    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                        @Suppress("DEPRECATION")
                        BasicTextField(
                            value = "",
                            onValueChange = {},
                            modifier = Modifier.fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .onGloballyPositioned {
                                    frame = it.boundsInWindow().toDpRect(density)
                                }
                                .testTag("TextField")
                        )
                    }
                }
            )
        }

        findNodeWithTag("TextField").tap()
        waitForIdle()

        assertEquals(expected = frame?.bottom, actual = screenSize.height - keyboardHeight)
    }

    @Test
    fun testImePaddingInDialogWithCustomDensity() = runUIKitInstrumentedTest {
        val customDensity = Density(density = 5f)
        var frame: DpRect? = null

        setContent {
            CompositionLocalProvider(LocalDensity provides customDensity) {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(
                        usePlatformInsets = false,
                        useSoftwareKeyboardInset = true,
                        usePlatformDefaultWidth = false
                    ),
                    content = {
                        Box(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                            @Suppress("DEPRECATION")
                            BasicTextField(
                                value = "",
                                onValueChange = {},
                                modifier = Modifier.fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .onGloballyPositioned {
                                        frame = it.boundsInWindow().toDpRect(density)
                                    }
                                    .testTag("TextField")
                            )
                        }
                    }
                )
            }
        }

        findNodeWithTag("TextField").tap()
        waitForIdle()

        assertEquals(expected = frame?.bottom, actual = screenSize.height - keyboardHeight)
    }
}

private fun List<*>.emptyOrAllEqual(): Boolean {
    var allItemsEqual = true
    forEachWithPrevious { prev, next ->
        if (prev != next) {
            allItemsEqual = false
        }
    }
    return allItemsEqual
}
