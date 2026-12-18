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
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.isSingleDialogScrimEnabled
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.InternalTestApi
import androidx.compose.ui.test.v2.runInternalSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, InternalTestApi::class)
class DialogScrimTest {
    @Test
    fun stackedDialogsUseTopmostVisibleScrim() = runInternalSkikoComposeUiTest(
        width = 100,
        height = 100,
    ) {
        val previousValue = ComposeUiFlags.isSingleDialogScrimEnabled
        try {
            ComposeUiFlags.isSingleDialogScrimEnabled = true
            var showUpperDialog by mutableStateOf(false)
            val lowerScrim = Color.Black.copy(alpha = 0.6f)
            val lowerDimmed = lowerScrim.compositeOver(Color.White)
            var upperScrim by mutableStateOf(lowerScrim)
            setContent {
                Box(Modifier.fillMaxSize().background(Color.White))
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(scrimColor = lowerScrim, animateTransition = false),
                ) {
                    Box(Modifier.size(40.dp).background(Color.White))
                }
                if (showUpperDialog) {
                    Dialog(
                        onDismissRequest = {},
                        properties = DialogProperties(
                            scrimColor = upperScrim,
                            animateTransition = true,
                        ),
                    ) {
                        Box(Modifier.size(20.dp).background(Color.Yellow))
                    }
                }
            }

            assertEquals(lowerDimmed, captureToImage().toPixelMap()[0, 0])
            showUpperDialog = true
            waitForIdle()
            val stacked = captureToImage().toPixelMap()
            assertEquals(lowerDimmed, stacked[0, 0], "Host background")
            assertEquals(lowerDimmed, stacked[35, 50], "Lower dialog")
            assertEquals(Color.Yellow, stacked[50, 50], "Upper dialog")

            upperScrim = Color.Transparent
            waitForIdle()
            val transparent = captureToImage().toPixelMap()
            assertEquals(lowerDimmed, transparent[0, 0], "Host background through the transparent scrim")
            assertEquals(Color.White, transparent[35, 50], "Lower dialog through the transparent scrim")

            val redScrim = Color.Red.copy(alpha = 0.6f)
            upperScrim = redScrim
            waitForIdle()
            assertEquals(redScrim.compositeOver(Color.White), captureToImage().toPixelMap()[0, 0])

            showUpperDialog = false
            waitForIdle()
            assertEquals(lowerDimmed, captureToImage().toPixelMap()[0, 0])
        } finally {
            ComposeUiFlags.isSingleDialogScrimEnabled = previousValue
        }
    }
}
