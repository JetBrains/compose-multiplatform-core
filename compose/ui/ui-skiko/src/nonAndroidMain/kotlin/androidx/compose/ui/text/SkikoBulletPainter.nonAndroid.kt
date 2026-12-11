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

package androidx.compose.ui.text

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.skiaShader
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.platform.ParagraphLayouter
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.util.fastForEachIndexed
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.paragraph.LineMetrics

/**
 * Draws the [Bullet] markers of a paragraph into its leading margin. Skia's paragraph has no
 * leading margin span, so they are painted right after the text.
 */
internal class SkikoBulletPainter(private val layouter: ParagraphLayouter) {
    private var _paint: Paint? = null
    private val paint: Paint
        get() = _paint ?: Paint().also { _paint = it }

    /** Built on first use: nothing an outline depends on changes while this painter is alive. */
    private var _outlines: Array<Outline?>? = null
    private val outlines: Array<Outline?>
        get() = _outlines ?: arrayOfNulls<Outline>(layouter.bullets.size).also { _outlines = it }

    /**
     * Paints the bullets of text drawn with [textColor]. A bullet without a brush of its own is
     * painted with [textColor] too.
     *
     * @param canvas canvas the paragraph's text is painted on
     * @param textDirection direction of the paragraph's text; the bullets are painted left of the
     *   lines of left-to-right text, and right of the lines of right-to-left text
     * @param lineMetricsForOffset metrics of the line the given text offset falls into, or `null`
     *   to skip the bullet starting at that offset
     * @param textColor color the text is drawn with, alpha included; the color of the text style if
     *   unspecified
     */
    fun paint(
        canvas: Canvas,
        textDirection: ResolvedTextDirection,
        lineMetricsForOffset: (Int) -> LineMetrics?,
        textColor: Color,
    ) {
        val textColor = textColor.takeOrElse { layouter.textStyle.color }
        // The text is drawn with its color, alpha included
        val textAlpha = if (textColor.isSpecified) textColor.alpha else 1f
        paintBullets(
            canvas = canvas,
            textDirection = textDirection,
            lineMetricsForOffset = lineMetricsForOffset,
            preparePaint = { bullet, size, _ ->
                val alpha = bulletAlpha(bullet, textAlpha)
                val bulletBrush = bullet.brush
                if (bulletBrush != null) {
                    bulletBrush.applyTo(size, paint, alpha)
                } else {
                    if (paint.shader != null) paint.shader = null
                    paint.color = textColor
                    paint.alpha = alpha
                }
            }
        )
    }

    /**
     * Paints the bullets of text drawn with [textBrush]. A bullet without a brush of its own is
     * painted with [textBrush] too, getting the colors at its position in the paragraph.
     *
     * @param canvas canvas the paragraph's text is painted on
     * @param textDirection direction of the paragraph's text; the bullets are painted left of the
     *   lines of left-to-right text, and right of the lines of right-to-left text
     * @param lineMetricsForOffset metrics of the line the given text offset falls into, or `null`
     *   to skip the bullet starting at that offset
     * @param textBrush brush the text is drawn with
     * @param textBrushSize size [textBrush] is applied with to draw the text
     * @param textBrushAlpha opacity [textBrush] is applied with to draw the text. `NaN` when
     *   [Paragraph.paint] is called without an alpha, as `BasicText` does for a [TextStyle] whose
     *   alpha is unspecified
     */
    fun paint(
        canvas: Canvas,
        textDirection: ResolvedTextDirection,
        lineMetricsForOffset: (Int) -> LineMetrics?,
        textBrush: Brush,
        textBrushSize: Size,
        textBrushAlpha: Float,
    ) {
        paintBullets(
            canvas = canvas,
            textDirection = textDirection,
            lineMetricsForOffset = lineMetricsForOffset,
            preparePaint = { bullet, size, offset ->
                val alpha = bulletAlpha(bullet, textBrushAlpha)
                val bulletBrush = bullet.brush
                if (bulletBrush != null) {
                    bulletBrush.applyTo(size, paint, alpha)
                } else {
                    // Applied to the whole paragraph, as it is to draw the text
                    textBrush.applyTo(textBrushSize, paint, alpha)
                    // Keep sampling the text's shader, if any, in paragraph coordinates, despite
                    // the canvas translation, so that the bullet gets the colors at its position in
                    // the paragraph, like the text next to it.
                    paint.shader = paint.shader?.skiaShader
                        ?.makeWithLocalMatrix(Matrix33.makeTranslate(-offset.x, -offset.y))
                        ?.asComposeShader()
                }
            }
        )
    }

    /**
     * Paints the bullets of the paragraph with [paint], set up with each bullet's draw style and
     * then by [preparePaint]. A bullet whose size or padding can't be resolved is skipped.
     *
     * @param canvas canvas the paragraph's text is painted on, in paragraph coordinates
     * @param textDirection direction of the paragraph's text; the bullets are painted left of the
     *   lines of left-to-right text, and right of the lines of right-to-left text
     * @param lineMetricsForOffset metrics of the line the given text offset falls into, or `null`
     *   to skip the bullet starting at that offset
     * @param preparePaint sets the rest of [paint] up to draw a bullet, clearing what the previous
     *   bullet left behind. Takes the bullet, its size, and its offset: the position of its
     *   top-left corner in the paragraph, which the canvas is translated to
     */
    private inline fun paintBullets(
        canvas: Canvas,
        textDirection: ResolvedTextDirection,
        lineMetricsForOffset: (Int) -> LineMetrics?,
        preparePaint: (bullet: Bullet, size: Size, offset: Offset) -> Unit,
    ) {
        val density = layouter.density
        val contextFontSize = layouter.defaultFont.size
        val layoutDirection = when (textDirection) {
            ResolvedTextDirection.Rtl -> LayoutDirection.Rtl
            else -> LayoutDirection.Ltr
        }

        layouter.bullets.fastForEachIndexed { index, range ->
            val bullet = range.item
            val widthPx = bullet.width.resolveBulletSizeToPx(density, contextFontSize)
            val heightPx = bullet.height.resolveBulletSizeToPx(density, contextFontSize)
            val gapPx = bullet.padding.resolveBulletSizeToPx(density, contextFontSize)
            if (widthPx.isNaN() || heightPx.isNaN() || gapPx.isNaN()) return@fastForEachIndexed

            val line = lineMetricsForOffset(range.start) ?: return@fastForEachIndexed
            if (isOnLineCutOffByMaxLines(range.start, line)) return@fastForEachIndexed
            val lineTop = (line.baseline - line.ascent).toFloat()
            val lineBottom = (line.baseline + line.descent).toFloat()
            val yCenter = (lineTop + lineBottom) / 2f
            val xStart = if (layoutDirection == LayoutDirection.Rtl) {
                line.right.toFloat() + gapPx
            } else {
                (line.left.toFloat() - (widthPx + gapPx)).coerceAtLeast(0f)
            }

            val size = Size(widthPx, heightPx)
            val outlines = outlines
            val outline = outlines[index]
                ?: bullet.shape.createOutline(size, layoutDirection, density).also {
                    outlines[index] = it
                }

            val offset = Offset(xStart, yCenter - heightPx / 2f)
            setDrawStyle(bullet)
            preparePaint(bullet, size, offset)
            canvas.save()
            canvas.translate(offset.x, offset.y)
            canvas.drawOutline(outline, paint)
            canvas.restore()
        }
    }

    /**
     * The line lookup falls back to the last laid out line for an offset on a line cut off by
     * maxLines. Skia counts a trailing line break into the line it ends, so an offset at the end of
     * the text may also belong to a following empty line that was not laid out.
     */
    private fun isOnLineCutOffByMaxLines(offset: Int, line: LineMetrics): Boolean {
        if (offset < line.endIncludingNewline) return false
        val text = layouter.text
        if (line.endIncludingNewline < text.length) return true
        var lineBreaks = 0
        for (i in 0 until offset) {
            if (text[i] == '\n' && ++lineBreaks > line.lineNumber) return true
        }
        return false
    }

    /**
     * Sets [paint] up with the draw style of [bullet]: fill, or stroke with its properties. Clears
     * the path effect the previous bullet's stroke may have left behind.
     *
     * @param bullet the bullet about to be drawn
     */
    private fun setDrawStyle(bullet: Bullet) {
        val drawStyle = bullet.drawStyle
        if (drawStyle is Stroke) {
            paint.style = PaintingStyle.Stroke
            paint.strokeWidth = drawStyle.width
            paint.strokeMiterLimit = drawStyle.miter
            paint.strokeCap = drawStyle.cap
            paint.strokeJoin = drawStyle.join
            paint.pathEffect = drawStyle.pathEffect
        } else {
            paint.style = PaintingStyle.Fill
            if (paint.pathEffect != null) paint.pathEffect = null
        }
    }

    /**
     * Returns the opacity to draw [bullet] with.
     *
     * @param bullet the bullet about to be drawn
     * @param textAlpha opacity the text is drawn with, or `NaN`
     * @return the alpha to draw [bullet] with.
     */
    private fun bulletAlpha(bullet: Bullet, textAlpha: Float): Float = when {
        !bullet.alpha.isNaN() -> bullet.alpha
        !textAlpha.isNaN() -> textAlpha
        // Paragraph.paint takes a NaN alpha to keep the current one, and BasicText passes NaN
        // when TextStyle.alpha is unspecified (see TextAnnotatedStringNode.draw).
        else -> 1f
    }
}

/**
 * Resolves a [Bullet]'s size or padding to pixels, mirroring the Android implementation: an
 * unspecified value falls back to [contextFontSize], and an unknown [TextUnit] type yields
 * [Float.NaN] so that the caller can skip the bullet instead of failing.
 */
internal fun TextUnit.resolveBulletSizeToPx(density: Density, contextFontSize: Float): Float =
    when {
        this == TextUnit.Unspecified -> contextFontSize
        isSp -> with(density) { toPx() }
        isEm -> contextFontSize * value
        else -> Float.NaN
    }
