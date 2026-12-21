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

package androidx.compose.ui.graphics.vector

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.internal.checkPrecondition
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize

/**
 * Creates a drawing environment that directs its drawing commands to an [ImageBitmap] which can be
 * drawn directly in another [DrawScope] instance. This is useful to cache complicated drawing
 * commands across frames especially if the content has not changed. Additionally some drawing
 * operations such as rendering paths are done purely in software so it is beneficial to cache the
 * result and render the contents directly through a texture as done by [DrawScope.drawImage]
 */
internal class DrawCache {

    @PublishedApi internal var mCachedImage: ImageBitmap? = null
    private var cachedCanvas: Canvas? = null
    private var size: IntSize = IntSize.Zero
    private var config: ImageBitmapConfig = ImageBitmapConfig.Argb8888

    private val cacheScope = CanvasDrawScope()

    // CMP-10876: the content that drawInto draws directly, without the cache, after the cache
    // bitmap could not be allocated
    private var uncachedDrawBlock: (DrawScope.() -> Unit)? = null

    /**
     * Draw the contents of the lambda with receiver scope into an [ImageBitmap] with the provided
     * size. If the same size is provided across calls, the same [ImageBitmap] instance is re-used
     * and the contents are cleared out before drawing content in it again
     */
    fun drawCachedImage(
        config: ImageBitmapConfig,
        size: IntSize,
        density: Density,
        layoutDirection: LayoutDirection,
        block: DrawScope.() -> Unit,
    ) {
        var targetImage = mCachedImage
        var targetCanvas = cachedCanvas
        if (
            targetImage == null ||
                targetCanvas == null ||
                size.width > targetImage.width ||
                size.height > targetImage.height ||
                this.config != config
        ) {
            targetImage = tryCreateImageBitmap(size, config)
            if (targetImage == null) {
                mCachedImage = null
                cachedCanvas = null
                this.size = size
                uncachedDrawBlock = block
                return
            }
            targetCanvas = Canvas(targetImage)

            mCachedImage = targetImage
            cachedCanvas = targetCanvas
            this.config = config
        }
        this.size = size
        uncachedDrawBlock = null
        cacheScope.draw(density, layoutDirection, targetCanvas, size.toSize()) {
            clear()
            block()
        }
        targetImage.prepareToDraw()
    }

    /** Draw the cached content into the provided [DrawScope] instance */
    fun drawInto(target: DrawScope, alpha: Float = 1.0f, colorFilter: ColorFilter? = null) {
        val targetImage = mCachedImage
        val block = uncachedDrawBlock
        if (targetImage == null && block != null) {
            drawUncached(target, block, alpha, colorFilter)
            return
        }
        checkPrecondition(targetImage != null) {
            "drawCachedImage must be invoked first before attempting to draw the result " +
                "into another destination"
        }
        target.drawImage(targetImage, srcSize = size, alpha = alpha, colorFilter = colorFilter)
    }

    /**
     * Draws [block] straight into [target], through a layer that applies [alpha] and
     * [colorFilter] the way [drawInto] applies them to the cached image.
     */
    private fun drawUncached(
        target: DrawScope,
        block: DrawScope.() -> Unit,
        alpha: Float,
        colorFilter: ColorFilter?,
    ) {
        val bounds = Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
        val layerPaint = Paint().also {
            it.alpha = alpha
            it.colorFilter = colorFilter
        }
        target.drawIntoCanvas { canvas ->
            canvas.saveLayer(bounds, layerPaint)
            try {
                target.block()
            } finally {
                canvas.restore()
            }
        }
    }

    /**
     * Helper method to clear contents of the draw environment from the given bounds of the
     * DrawScope
     */
    private fun DrawScope.clear() {
        drawRect(color = Color.Black, blendMode = BlendMode.Clear)
    }
}

/**
 * Returns `null` when the pixels of the cache bitmap cannot be allocated (CMP-10876): on skiko
 * targets ImageBitmap() reports a failed native allocation with an [IllegalStateException].
 */
private fun tryCreateImageBitmap(size: IntSize, config: ImageBitmapConfig): ImageBitmap? =
    try {
        ImageBitmap(size.width, size.height, config = config)
    } catch (e: IllegalStateException) {
        null
    }

/**
 * Provides a [DrawCache] for a given draw size and bitmap configuration.
 *
 * Decouples [VectorComponent] from the caching strategy.
 */
internal fun interface DrawCacheProvider {
    /** Returns a [DrawCache] for the given [size] and [config]. */
    fun provide(size: IntSize, config: ImageBitmapConfig): DrawCache
}
