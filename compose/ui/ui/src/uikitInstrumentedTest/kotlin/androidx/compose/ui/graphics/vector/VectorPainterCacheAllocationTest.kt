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

package androidx.compose.ui.graphics.vector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.test.captureScreenshot
import androidx.compose.ui.test.runUIKitInstrumentedTest
import androidx.compose.ui.test.utils.forEachSampledPixel
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// CMP-10876
class VectorPainterCacheAllocationTest {
    // 2^28 x 2^28 is a valid Skia size whose pixel buffer (2^58 bytes) cannot be allocated on any
    // device: the same allocPixels failure that a small icon cache meets under memory pressure.
    private val unallocatableSize = 1 shl 28

    private val vector =
        ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        )
            .addPath(
                pathData =
                    PathData {
                        moveTo(0f, 0f)
                        lineTo(24f, 0f)
                        lineTo(24f, 24f)
                        lineTo(0f, 24f)
                        close()
                    },
                fill = SolidColor(Color.Red),
            )
            .build()

    @Test
    fun imageBitmapReportsFailedPixelAllocation() = runUIKitInstrumentedTest {
        // The container registers the platform graphics that ImageBitmap() resolves.
        setContent { Box(Modifier.size(24.dp)) }
        waitForIdle()

        assertFailsWith<IllegalStateException> { ImageBitmap(unallocatableSize, unallocatableSize) }
    }

    @Test
    fun vectorPainterDrawsWhenCacheBitmapCannotBeAllocated() = runUIKitInstrumentedTest {
        var frameDrawn = false
        setContent {
            val painter = rememberVectorPainter(vector)
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val side = unallocatableSize.toFloat()
                    with(painter) { draw(Size(side, side)) }
                    frameDrawn = true
                }
            )
        }

        waitUntil(conditionDescription = "the vector icon frame was drawn") { frameDrawn }
        waitForIdle()

        // The vector is one red square scaled far beyond the screen: drawn at all, it covers it.
        var sampledPixels = 0
        var redPixels = 0
        captureScreenshot()!!.forEachSampledPixel(maxSamples = 100) { _, _, color ->
            sampledPixels++
            if (color == Color.Red) redPixels++
        }

        assertTrue(sampledPixels > 0, "Screenshot did not contain any pixels")
        assertEquals(sampledPixels, redPixels, "The vector was not drawn without its cache")
    }
}
