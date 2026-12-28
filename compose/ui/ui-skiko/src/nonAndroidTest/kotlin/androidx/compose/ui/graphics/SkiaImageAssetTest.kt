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

package androidx.compose.ui.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace as SkColorSpace
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Paint as SkPaint
import org.jetbrains.skia.PaintFilterCanvas
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.use

@OptIn(InternalComposeUiApi::class)
class SkiaImageAssetTest {
    init {
        registerSkikoComposeImplementation()
    }

    @Test
    fun ownedImageBitmap_reusesCachedSkiaImageAndInvalidatesOnCanvasMutation() {
        val bitmap = ImageBitmap(16, 16).apply { fill(Color.Red); prepareToDraw() }
        val first = bitmap.useSkiaImage { it }
        assertFalse(first.isClosed)

        val target = ImageBitmap(16, 16)
        repeat(10) { Canvas(target).drawImage(bitmap, Offset.Zero, Paint()) }
        assertFalse(first.isClosed)
        assertSame(first, bitmap.useSkiaImage { it })
        assertEquals(Color.Red, target.toPixelMap()[8, 8])

        bitmap.fill(Color.Blue)
        assertEquals(Color.Blue, bitmap.renderCenterPixel())
        val second = bitmap.useSkiaImage { it }
        assertTrue(first.isClosed)
        assertNotSame(first, second)
        assertFalse(second.isClosed)
    }

    @Test
    fun exposingAsSkiaBitmap_closesCachedSnapshotAndDrawsDirectMutationsWithoutNotify() {
        val bitmap = ImageBitmap(8, 8).apply { fill(Color.Red); prepareToDraw() }
        val cachedSnapshot = bitmap.useSkiaImage { it }
        assertFalse(cachedSnapshot.isClosed)

        val rawBitmap = bitmap.asSkiaBitmap()
        assertTrue(cachedSnapshot.isClosed)

        assertNotNull(rawBitmap.peekPixels()).use { pixmap ->
            assertTrue(pixmap.erase(Color.Green.toArgb()))
        }
        assertEquals(Color.Green, bitmap.renderCenterPixel())
    }

    @Test
    fun reentrantInvalidationDuringPaintFilterCanvas_keepsInFlightSkiaImageAliveUntilDrawReturns() {
        val owned = ImageBitmap(8, 8).apply { fill(Color.Red); prepareToDraw() }
        val inFlightSnapshot = owned.useSkiaImage { it }
        assertFalse(inFlightSnapshot.isClosed)

        Surface.makeRasterN32Premul(8, 8).use { surface ->
            val filterCanvas = object : PaintFilterCanvas(surface.canvas, false) {
                override fun onFilter(paint: SkPaint): Boolean {
                    owned.asSkiaBitmap()
                    assertFalse(inFlightSnapshot.isClosed)
                    return true
                }
            }
            filterCanvas.use {
                it.asComposeCanvas().drawImage(owned, Offset.Zero, Paint())
            }
            assertTrue(inFlightSnapshot.isClosed)
            assertEquals(Color.Red, surface.makeImageSnapshot().use { it.toComposeImageBitmap() }.toPixelMap()[4, 4])
        }
    }

    @Test
    fun recordedGraphicsLayer_retainsSnapshotAfterMutableBitmapIsMutated() {
        val graphicsContext = SkiaGraphicsContext()
        try {
            val bitmap = ImageBitmap(16, 16).apply { fill(Color.Red); prepareToDraw() }
            val redSnapshot = bitmap.useSkiaImage { it }

            val layer = graphicsContext.createGraphicsLayer()
            layer.record(Density(1f), LayoutDirection.Ltr, IntSize(16, 16)) { drawImage(bitmap) }

            bitmap.fill(Color.Blue)
            bitmap.prepareToDraw()
            assertTrue(redSnapshot.isClosed)

            val layerOutput = ImageBitmap(16, 16)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(layerOutput), Size(16f, 16f)) {
                drawLayer(layer)
            }
            assertEquals(Color.Red, layerOutput.toPixelMap()[8, 8])
            assertEquals(Color.Blue, bitmap.renderCenterPixel())

            graphicsContext.releaseGraphicsLayer(layer)
        } finally {
            graphicsContext.close()
        }
    }

    @Test
    fun prepareToDraw_handlesUnallocatedAndResetBitmap() {
        Bitmap().asComposeImageBitmap().prepareToDraw()

        val bitmap = ImageBitmap(8, 8).apply { fill(Color.Red); prepareToDraw() }
        val snapshot = bitmap.useSkiaImage { it }
        assertFalse(snapshot.isClosed)

        bitmap.asSkiaBitmap().reset()
        assertTrue(snapshot.isClosed)
        bitmap.prepareToDraw()
    }

    @Test
    fun extractSubsetAndSetPixelRef_withIdenticalGenerationId_drawUpdatedPixels() {
        val atlas = ImageBitmap(16, 8)
        Canvas(atlas).apply {
            drawRect(Rect(0f, 0f, 8f, 8f), Paint().apply { color = Color.Red })
            drawRect(Rect(8f, 0f, 16f, 8f), Paint().apply { color = Color.Blue })
        }

        Bitmap().use { tile ->
            val source = atlas.asSkiaBitmap()
            assertTrue(source.extractSubset(tile, IRect.makeXYWH(0, 0, 8, 8)))
            val wrapped = tile.asComposeImageBitmap()
            val generation = tile.generationId

            assertEquals(Color.Red, wrapped.renderCenterPixel())

            assertTrue(source.extractSubset(tile, IRect.makeXYWH(8, 0, 8, 8)))
            assertEquals(generation, tile.generationId)
            assertEquals(Color.Blue, wrapped.toPixelMap()[4, 4])
            assertEquals(Color.Blue, wrapped.renderCenterPixel())

            assertNotNull(source.pixelRef).use { pixelRef ->
                tile.setPixelRef(pixelRef, 0, 0)
                assertEquals(generation, tile.generationId)
                assertEquals(Color.Red, wrapped.renderCenterPixel())
                assertTrue(tile.setAlphaType(ColorAlphaType.OPAQUE))
                assertEquals(generation, tile.generationId)
                assertEquals(Color.Red, wrapped.renderCenterPixel())
            }
        }
    }

    @Test
    fun reusingSubsetWithAnotherColorSpace_updatesDrawnPixels() =
        assertColorSpaceRetargetUpdatesDrawnPixels { source, tile, region ->
            assertTrue(source.extractSubset(tile, region))
        }

    @Test
    fun swappingInAnotherColorSpace_updatesDrawnPixels() =
        assertColorSpaceRetargetUpdatesDrawnPixels { source, tile, _ ->
            source.swap(tile)
        }

    @Test
    fun ownedImageBitmap_exposingAsSkiaBitmap_detectsSwapColorSpaceRetarget() {
        val owned = ImageBitmap(8, 8).apply { fill(Color(0xFF808080)); prepareToDraw() }
        val initialSnapshot = owned.useSkiaImage { it }
        assertTrue(owned.renderCenterPixel().red in 0.49f..0.51f)

        val escaped = owned.asSkiaBitmap()
        assertTrue(initialSnapshot.isClosed)

        val generation = escaped.generationId
        Bitmap().use { linear ->
            val info = escaped.imageInfo.withColorSpace(SkColorSpace.sRGBLinear)
            assertTrue(linear.setImageInfo(info, escaped.rowBytes))
            assertNotNull(escaped.pixelRef).use { linear.setPixelRef(it, 0, 0) }
            val expected = linear.asComposeImageBitmap().renderCenterPixel()
            linear.swap(escaped)
            assertEquals(generation, escaped.generationId)
            assertTrue(expected.red in 0.72f..0.75f, "Linear sRGB pixel: $expected")
            assertEquals(expected, owned.renderCenterPixel())
        }
    }

    private fun assertColorSpaceRetargetUpdatesDrawnPixels(
        retarget: (Bitmap, Bitmap, IRect) -> Unit,
    ) {
        val atlas = ImageBitmap(8, 8).apply { fill(Color(0xFF808080)) }
        val source = atlas.asSkiaBitmap()
        val region = IRect.makeXYWH(0, 0, 8, 8)
        Bitmap().use { tile ->
            assertTrue(source.extractSubset(tile, region))
            val image = tile.asComposeImageBitmap()
            val generation = tile.generationId
            val before = image.renderCenterPixel()
            assertTrue(before.red in 0.49f..0.51f, "sRGB pixel: $before")

            Bitmap().use { linear ->
                val info = source.imageInfo.withColorSpace(SkColorSpace.sRGBLinear)
                assertTrue(linear.setImageInfo(info, source.rowBytes))
                assertNotNull(source.pixelRef).use { linear.setPixelRef(it, 0, 0) }
                val expected = linear.asComposeImageBitmap().renderCenterPixel()
                retarget(linear, tile, region)
                assertEquals(generation, tile.generationId)
                assertTrue(expected.red in 0.72f..0.75f, "Linear sRGB pixel: $expected")
                assertEquals(expected, image.renderCenterPixel())
            }
        }
    }

    private fun ImageBitmap.fill(color: Color) {
        Canvas(this).drawRect(
            Rect(0f, 0f, width.toFloat(), height.toFloat()),
            Paint().apply { this.color = color },
        )
    }

    private fun ImageBitmap.renderCenterPixel(): Color {
        val out = ImageBitmap(width, height)
        Canvas(out).drawImage(this, Offset.Zero, Paint())
        return out.toPixelMap()[width / 2, height / 2]
    }
}
