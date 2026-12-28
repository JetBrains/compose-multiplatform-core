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
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.platform.clearSkikoComposeImplementation
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace as SkColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.jetbrains.skia.impl.use

@OptIn(InternalComposeUiApi::class)
class SkikoImageBitmapTest {

    @BeforeTest
    fun setup() {
        registerSkikoComposeImplementation()
    }

    @AfterTest
    fun tearDown() {
        clearSkikoComposeImplementation()
    }

    @Test
    fun decodeToImageBitmap_preservesEmbeddedDisplayP3ColorSpaceOnSrgbOutput() {
        val imageBitmap = makeDisplayP3Png(r = 234, g = 51, b = 35).decodeToImageBitmap()
        assertEquals(Color.Red, imageBitmap.toPixelMap()[0, 0])
        assertEquals(Color.Red, drawAndReadRawColor(imageBitmap, SkColorSpace.sRGB))
    }

    @Test
    fun decodeToImageBitmap_preservesWideGamutDisplayP3ValuesOnDisplayP3Surface() {
        val imageBitmap = makeDisplayP3Png(r = 255, g = 0, b = 0).decodeToImageBitmap()
        assertEquals(Color.Red, drawAndReadRawColor(imageBitmap, SkColorSpace.displayP3))
    }

    @Test
    fun toComposeImageBitmap_preservesExplicitSkiaColorSpaces() {
        val cases = listOf(
            SkColorSpace.sRGB to ColorSpaces.Srgb,
            SkColorSpace.sRGBLinear to ColorSpaces.LinearSrgb,
            SkColorSpace.displayP3 to ColorSpaces.DisplayP3,
        )

        for ((skiaColorSpace, expectedComposeColorSpace) in cases) {
            val imageInfo = ImageInfo(1, 1, ColorType.RGBA_8888, ColorAlphaType.PREMUL, skiaColorSpace)
            Image.makeRaster(imageInfo, byteArrayOf(234.toByte(), 51, 35, 255.toByte()), 4).use { image ->
                val bitmap = image.toComposeImageBitmap()
                assertEquals(expectedComposeColorSpace, bitmap.colorSpace)
                assertEquals(skiaColorSpace, bitmap.asSkiaBitmap().colorSpace)
            }
        }
    }

    @Test
    fun toComposeImageBitmap_keepsNullColorSpaceUntagged() {
        val imageInfo = ImageInfo(1, 1, ColorType.RGBA_8888, ColorAlphaType.PREMUL, null)
        Image.makeRaster(imageInfo, byteArrayOf(234.toByte(), 51, 35, 255.toByte()), 4).use { image ->
            val bitmap = image.toComposeImageBitmap()
            assertNull(bitmap.asSkiaBitmap().colorSpace)
            assertEquals(ColorSpaces.Srgb, bitmap.colorSpace)
            assertEquals(Color(234, 51, 35, 255), bitmap.toPixelMap()[0, 0])
        }
    }

    private fun makeDisplayP3Png(r: Int, g: Int, b: Int): ByteArray {
        val imageInfo = ImageInfo(1, 1, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL, SkColorSpace.displayP3)
        val pixels = byteArrayOf(r.toByte(), g.toByte(), b.toByte(), 255.toByte())
        return Image.makeRaster(imageInfo, pixels, 4).use { image ->
            image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
        }
    }

    private fun drawAndReadRawColor(imageBitmap: ImageBitmap, surfaceColorSpace: SkColorSpace): Color =
        Surface.makeRaster(ImageInfo.makeN32Premul(1, 1, surfaceColorSpace)).use { surface ->
            surface.canvas.asComposeCanvas().drawImage(imageBitmap, Offset.Zero, Paint())
            Bitmap().use { dst ->
                dst.allocPixels(ImageInfo(1, 1, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL, null))
                surface.readPixels(dst, 0, 0)
                Color(dst.getColor(0, 0))
            }
        }
}
