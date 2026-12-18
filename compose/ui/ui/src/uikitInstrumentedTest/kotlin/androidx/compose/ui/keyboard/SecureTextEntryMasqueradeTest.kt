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

package androidx.compose.ui.keyboard

import androidx.compose.ui.platform.DetachedTextEditingDelegate
import androidx.compose.ui.platform.SkikoUITextInputTraits
import androidx.compose.ui.window.NativeTextInputView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretCPointer
import kotlinx.cinterop.invoke
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSSelectorFromString
import platform.UIKit.UITextField
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.objc.class_getInstanceMethod
import platform.objc.imp_implementationWithBlock
import platform.objc.imp_removeBlock
import platform.objc.method_getImplementation
import platform.objc.method_setImplementation

/**
 * UIKit, accessibility and third-party SDKs send `-isKindOfClass:` to views at any point of their
 * life, including from `-[UIView initWithFrame:]`, before the Kotlin subclass has assigned its
 * state (CMP-11241).
 */
internal class SecureTextEntryMasqueradeTest {
    private object SecureInputTraits : SkikoUITextInputTraits {
        override fun isSecureTextEntry(): Boolean = true
    }

    @OptIn(BetaInteropApi::class)
    @Test
    fun testIsKindOfClassWhileNativeTextInputViewIsInitializing() {
        val answersDuringInit = mutableListOf<Boolean>()

        val view = sendingIsKindOfClassFromAddGestureRecognizer(answersDuringInit::add) {
            NativeTextInputView(
                initialInput = DetachedTextEditingDelegate(inputTraits = SecureInputTraits)
            )
        }

        assertTrue(
            answersDuringInit.isNotEmpty(),
            "-isKindOfClass: was never sent while the view was initializing."
        )
        assertEquals(
            listOf(false),
            answersDuringInit.distinct(),
            "A view that is still initializing has no input traits to masquerade with."
        )
        // The masquerade consults the subclass only after the view has been in a window.
        UIWindow().addSubview(view)
        assertTrue(
            view.isKindOfClass(UITextField),
            "Once it entered a window, a secure input view must report itself as a UITextField."
        )
    }

    /**
     * Runs [block] while `-[UIView addGestureRecognizer:]` first sends `-isKindOfClass:` to its
     * receiver, as a UIKit or third-party hook on view setup would. `NativeTextInputView` adds a
     * gesture recognizer from its initializer, before its `input` property is assigned.
     */
    @OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
    private fun <T> sendingIsKindOfClassFromAddGestureRecognizer(
        onAnswer: (Boolean) -> Unit,
        block: () -> T
    ): T {
        val selector = NSSelectorFromString("addGestureRecognizer:")
        val method = class_getInstanceMethod(UIView.`class`(), selector)
        val originalImp = method_getImplementation(method)
        val original = originalImp!!
            .reinterpret<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Unit>>()
        val probe: (Any?, Any?) -> Unit = { receiver, recognizer ->
            val view = receiver as UIView
            if (view is NativeTextInputView) {
                onAnswer(view.isKindOfClass(UITextField))
            }
            original(
                interpretCPointer<COpaque>(view.objcPtr()),
                selector,
                interpretCPointer<COpaque>(recognizer.objcPtr())
            )
        }
        val probeImp = imp_implementationWithBlock(probe)

        method_setImplementation(method, probeImp)
        try {
            return block()
        } finally {
            method_setImplementation(method, originalImp)
            imp_removeBlock(probeImp)
        }
    }
}
