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
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.isSingleDialogScrimEnabled
import androidx.compose.ui.platform.RenderingTestScope
import androidx.compose.ui.platform.renderingTest
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class DesktopDialogTest {
    private val scrim = Color.Black.copy(alpha = 0.6f)

    @Test
    fun lastScrimFadesWhenStackIsDismissedTogether() = scrimRenderingTest {
        var showDialogs by mutableStateOf(true)
        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            if (showDialogs) {
                val properties = DialogProperties(scrimColor = scrim, animateTransition = true)
                repeat(2) { Dialog(onDismissRequest = {}, properties = properties) {} }
            }
        }
        awaitNextRender()
        skipRendersUntilIdle()
        val dimmed = scrim.compositeOver(Color.White)
        assertEquals(dimmed, colorOfCornerPixel(), "Both dialogs are visible")

        showDialogs = false
        val frames = List(5) {
            currentTimeMillis += 16
            awaitNextRender()
            colorOfCornerPixel()
        }
        skipRendersUntilIdle()

        assertTrue(
            frames.any { it.red > dimmed.red && it.red < Color.White.red },
            "Expected an intermediate fade after dismissing both dialogs. Captured $frames.",
        )
        assertEquals(Color.White, colorOfCornerPixel())
    }

    @Test
    fun dialogScrimsCompositeWhenSingleScrimIsDisabled() = scrimRenderingTest(singleScrim = false) {
        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            val properties = DialogProperties(scrimColor = scrim, animateTransition = false)
            repeat(2) { Dialog(onDismissRequest = {}, properties = properties) {} }
        }
        awaitNextRender()
        skipRendersUntilIdle()

        assertEquals(scrim.compositeOver(scrim.compositeOver(Color.White)), colorOfCornerPixel())
    }

    @Test
    fun scrimDoesNotFadeDuringHandoff() = scrimRenderingTest {
        var showUpperDialog by mutableStateOf(false)
        setContent {
            Box(Modifier.fillMaxSize().background(Color.White))
            Dialog(
                onDismissRequest = {},
                properties = DialogProperties(scrimColor = scrim, animateTransition = false),
            ) {}
            if (showUpperDialog) {
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(scrimColor = scrim, animateTransition = true),
                ) {}
            }
        }
        awaitNextRender()
        skipRendersUntilIdle()
        val dimmed = scrim.compositeOver(Color.White)
        assertEquals(dimmed, colorOfCornerPixel(), "Only the lower dialog is visible")

        showUpperDialog = true
        awaitNextRender()
        assertEquals(dimmed, colorOfCornerPixel(), "The upper dialog is appearing")
        skipRendersUntilIdle()

        showUpperDialog = false
        awaitNextRender()
        assertEquals(dimmed, colorOfCornerPixel(), "The upper dialog is dismissing")
        skipRendersUntilIdle()
        assertEquals(dimmed, colorOfCornerPixel(), "The upper dialog has closed")
    }

    @Test
    fun scrimDisappearsAfterDialogHideAnimation() = renderingTest(width = 200, height = 200) {
        var showDialog by mutableStateOf(true)

        setContent {
            if (showDialog) {
                Dialog(onDismissRequest = {}) {
                    Box(Modifier.size(50.dp))
                }
            }
        }

        // Settle the shown state (the appearance animation also runs through the frame loop).
        awaitNextRender()
        skipRendersUntilIdle()
        assertEquals(Color.Black.copy(alpha = 0.6f), colorOfCornerPixel())

        // Dismiss the dialog and let the on-demand loop run the hide animation to completion.
        showDialog = false
        skipRendersUntilIdle()

        assertEquals(Color.Transparent, colorOfCornerPixel())
    }

    private fun RenderingTestScope.colorOfCornerPixel(): Color =
        surface.makeImageSnapshot().use { it.toComposeImageBitmap().toPixelMap()[0, 0] }

    private fun scrimRenderingTest(
        singleScrim: Boolean = true,
        block: suspend RenderingTestScope.() -> Unit,
    ) = renderingTest(width = 100, height = 100) {
        val previousValue = ComposeUiFlags.isSingleDialogScrimEnabled
        try {
            ComposeUiFlags.isSingleDialogScrimEnabled = singleScrim
            block()
        } finally {
            ComposeUiFlags.isSingleDialogScrimEnabled = previousValue
        }
    }
}
