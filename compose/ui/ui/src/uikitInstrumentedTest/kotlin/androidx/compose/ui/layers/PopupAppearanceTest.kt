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

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.findNodeWithLabel
import androidx.compose.ui.test.findNodeWithLabelOrNull
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toDpRect
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController

class PopupAppearanceTest {
    @Test
    fun dropdownMenuOpensNearTapAtBottomOfFullScreenAnchor() = runUIKitInstrumentedTest {
        val menuOffset = mutableStateOf<DpOffset?>(null)
        var lastItemBounds: DpRect? = null
        setContent {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures { tap ->
                        menuOffset.value = DpOffset(tap.x.toDp(), (tap.y - size.height).toDp())
                    }
                }
            ) {
                menuOffset.value?.let { offset ->
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { menuOffset.value = null },
                        offset = offset,
                        properties = PopupProperties(focusable = false),
                    ) {
                        DropdownMenuItem(text = { Text("First") }, onClick = {})
                        DropdownMenuItem(text = { Text("Second") }, onClick = {})
                        DropdownMenuItem(
                            text = { Text("Third") },
                            onClick = {},
                            modifier = Modifier.onGloballyPositioned {
                                lastItemBounds = it.boundsInWindow().toDpRect(density)
                            },
                        )
                    }
                }
            }
        }

        val tapPosition = DpOffset(screenSize.width / 2, screenSize.height - 18.dp)
        tap(tapPosition)
        waitForIdle()

        val itemBounds = assertNotNull(lastItemBounds)
        val distanceAboveTap = tapPosition.y - itemBounds.bottom
        assertTrue(
            distanceAboveTap in 0.dp..96.dp,
            "Expected the menu near and above the tap at ${tapPosition.y}, last item: $itemBounds",
        )
    }

    @Test
    fun testPopupAppearanceAfterModalVCPresentation() = runUIKitInstrumentedTest {
        val showPopup = mutableStateOf(true)
        setContent {
            if (showPopup.value) {
                Popup(
                    properties = PopupProperties(dismissOnClickOutside = false, focusable = true)
                ) {
                    Text("Popup")
                }
            }
        }

        // Hide popup
        showPopup.value = false
        waitForIdle()
        val popupExists = findNodeWithLabelOrNull("Popup") != null
        assertFalse(popupExists)

        // Show and hide modal view controller
        var presented = false
        val safari = SFSafariViewController(uRL = NSURL(string = "https://jb.gg"))
        viewController.presentViewController(safari, true) {
            presented = true
        }
        waitUntil { presented }
        viewController.dismissViewControllerAnimated(true) {
            presented = false
        }
        waitUntil { !presented }

        // Show popup
        showPopup.value = true
        waitForIdle()
        assertNotNull(findNodeWithLabel("Popup"))
    }
}