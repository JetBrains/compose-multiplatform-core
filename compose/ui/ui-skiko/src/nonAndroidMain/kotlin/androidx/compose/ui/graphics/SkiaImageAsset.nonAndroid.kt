/*
 * Copyright 2020 The Android Open Source Project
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

@file:JvmName("SkiaImageAsset_skikoKt")

package androidx.compose.ui.graphics

import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlin.jvm.JvmName
import kotlin.math.abs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorSpace as SkColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.impl.use

/**
 * Create an [ImageBitmap] from the given [Bitmap]. Note this does
 * not create a copy of the original [Bitmap] and changes to it
 * will modify the returned [ImageBitmap]
 */
fun Bitmap.asComposeImageBitmap(): ImageBitmap =
    SkiaBackedImageBitmap(this, hasExternalBitmapRef = true)

internal fun Bitmap.asOwnedComposeImageBitmap(): ImageBitmap =
    SkiaBackedImageBitmap(this, hasExternalBitmapRef = false)

/**
 * Create an [ImageBitmap] from the given [Image].
 */
fun Image.toComposeImageBitmap(): ImageBitmap = toBitmap().asOwnedComposeImageBitmap()

// Split into expect/actual to use a faster implementation for web
// See web implementation for details and the reason.
internal expect fun Image.toBitmap(): Bitmap

/**
 * Obtain a reference to the [org.jetbrains.skia.Bitmap]
 *
 * @Throws UnsupportedOperationException if this [ImageBitmap] is not backed by an
 * org.jetbrains.skia.Image
 */
fun ImageBitmap.asSkiaBitmap(): Bitmap =
    when (this) {
        is SkiaBackedImageBitmap -> exposeExternalBitmap()
        else -> throw UnsupportedOperationException("Unable to obtain org.jetbrains.skia.Image")
    }

internal fun ImageBitmap.internalSkiaBitmap(): Bitmap =
    when (this) {
        is SkiaBackedImageBitmap -> bitmap
        else -> asSkiaBitmap()
    }

internal inline fun <R> ImageBitmap.useSkiaImage(block: (Image) -> R): R =
    when (this) {
        is SkiaBackedImageBitmap -> useCachedOrTransientImage(block)
        else -> Image.makeFromBitmap(asSkiaBitmap()).use(block)
    }

internal class SkiaBackedImageBitmap(
    val bitmap: Bitmap,
    hasExternalBitmapRef: Boolean = true,
) : ImageBitmap {
    internal class CachedSkiaImage(
        val image: Image,
        val generationId: Int,
    ) {
        var refs: Int = 1
    }

    private val lock = SynchronizedObject()
    private var cachedImage: CachedSkiaImage? = null
    private var hasExternalBitmapRef: Boolean = hasExternalBitmapRef

    override val colorSpace = bitmap.colorSpace.toComposeColorSpace()
    override val config = bitmap.colorType.toComposeConfig()
    override val hasAlpha = !bitmap.isOpaque
    override val height get() = bitmap.height
    override val width get() = bitmap.width

    internal fun exposeExternalBitmap(): Bitmap {
        var toClose: Image? = null
        synchronized(lock) {
            hasExternalBitmapRef = true
            toClose = detachCachedImageLocked()
        }
        toClose?.closeIfOpen()
        return bitmap
    }

    internal inline fun <R> useCachedOrTransientImage(block: (Image) -> R): R {
        val slot = acquireOwnedImage() ?: return Image.makeFromBitmap(bitmap).use(block)
        try {
            return block(slot.image)
        } finally {
            releaseOwnedImage(slot)
        }
    }

    override fun prepareToDraw() {
        var toClose: Image? = null
        try {
            synchronized(lock) {
                if (hasExternalBitmapRef || bitmap.isClosed || !bitmap.isReadyToDraw) {
                    toClose = detachCachedImageLocked()
                } else {
                    val generationId = bitmap.generationId
                    val current = cachedImage
                    if (current == null || current.image.isClosed || current.generationId != generationId) {
                        toClose = detachCachedImageLocked()
                        cachedImage = CachedSkiaImage(Image.makeFromBitmap(bitmap), generationId)
                    }
                }
            }
        } finally {
            toClose?.closeIfOpen()
        }
    }

    internal fun acquireOwnedImage(): CachedSkiaImage? {
        var toClose: Image? = null
        try {
            return synchronized(lock) {
                if (hasExternalBitmapRef) {
                    toClose = detachCachedImageLocked()
                    null
                } else {
                    val generationId = bitmap.generationId
                    val current = cachedImage
                    val active = if (
                        current != null &&
                        !current.image.isClosed &&
                        current.generationId == generationId
                    ) {
                        current
                    } else {
                        toClose = detachCachedImageLocked()
                        CachedSkiaImage(Image.makeFromBitmap(bitmap), generationId).also {
                            cachedImage = it
                        }
                    }
                    active.refs++
                    active
                }
            }
        } finally {
            toClose?.closeIfOpen()
        }
    }

    internal fun releaseOwnedImage(slot: CachedSkiaImage) {
        val shouldClose = synchronized(lock) {
            --slot.refs == 0
        }
        if (shouldClose) {
            slot.image.closeIfOpen()
        }
    }

    private fun detachCachedImageLocked(): Image? {
        val current = cachedImage ?: return null
        cachedImage = null
        return if (--current.refs == 0) current.image else null
    }

    private fun Image.closeIfOpen() {
        if (!isClosed) close()
    }

    override fun readPixels(
        buffer: IntArray,
        startX: Int,
        startY: Int,
        width: Int,
        height: Int,
        bufferOffset: Int,
        stride: Int
    ) {
        // similar to https://cs.android.com/android/platform/superproject/+/42c50042d1f05d92ecc57baebe3326a57aeecf77:frameworks/base/graphics/java/android/graphics/Bitmap.java;l=2007
        val lastScanline: Int = bufferOffset + (height - 1) * stride
        require(startX >= 0 && startY >= 0)
        require(width > 0 && startX + width <= this.width)
        require(height > 0 && startY + height <= this.height)
        require(abs(stride) >= width)
        require(bufferOffset >= 0 && bufferOffset + width <= buffer.size)
        require(lastScanline >= 0 && lastScanline + width <= buffer.size)

        // similar to https://cs.android.com/android/platform/superproject/+/9054ca2b342b2ea902839f629e820546d8a2458b:frameworks/base/libs/hwui/jni/Bitmap.cpp;l=898;bpv=1
        val colorInfo = ColorInfo(
            ColorType.BGRA_8888,
            ColorAlphaType.UNPREMUL,
            SkColorSpace.sRGB
        )
        val imageInfo = ImageInfo(colorInfo, width, height)
        val bytesPerPixel = 4
        val bytes = bitmap.readPixels(imageInfo, stride * bytesPerPixel, startX, startY)!!
        bytes.putBytesInto(buffer, bufferOffset, bytes.size / bytesPerPixel)
    }
}

internal expect fun ByteArray.putBytesInto(array: IntArray, offset: Int, length: Int)

// TODO(demin): [API] maybe we should use:
//  `else -> throw UnsupportedOperationException()`
//  in toSkiaColorType/toComposeConfig/toComposeColorSpace/toSkiaColorSpace
//  see [https://android-review.googlesource.com/c/platform/frameworks/support/+/1429835/comment/c219501b_63c3d1fe/]

private fun ImageBitmapConfig.toSkiaColorType() = when (this) {
    ImageBitmapConfig.Argb8888 -> ColorType.N32
    ImageBitmapConfig.Alpha8 -> ColorType.ALPHA_8
    ImageBitmapConfig.Rgb565 -> ColorType.RGB_565
    ImageBitmapConfig.F16 -> ColorType.RGBA_F16
    else -> ColorType.N32
}

private fun ColorType.toComposeConfig() = when (this) {
    ColorType.N32 -> ImageBitmapConfig.Argb8888
    ColorType.ALPHA_8 -> ImageBitmapConfig.Alpha8
    ColorType.RGB_565 -> ImageBitmapConfig.Rgb565
    ColorType.RGBA_F16 -> ImageBitmapConfig.F16
    else -> ImageBitmapConfig.Argb8888
}

private fun SkColorSpace?.toComposeColorSpace(): ColorSpace {
    return when (this) {
        SkColorSpace.sRGB -> ColorSpaces.Srgb
        SkColorSpace.sRGBLinear -> ColorSpaces.LinearSrgb
        SkColorSpace.displayP3 -> ColorSpaces.DisplayP3
        else -> ColorSpaces.Srgb
    }
}

// TODO(demin): support all color spaces.
//  to do this we need to implement SkColorSpace::MakeRGB in skia
private fun ColorSpace.toSkiaColorSpace(): SkColorSpace {
    return when (this) {
        ColorSpaces.Srgb -> SkColorSpace.sRGB
        ColorSpaces.LinearSrgb -> SkColorSpace.sRGBLinear
        ColorSpaces.DisplayP3 -> SkColorSpace.displayP3
        else -> SkColorSpace.sRGB
    }
}
