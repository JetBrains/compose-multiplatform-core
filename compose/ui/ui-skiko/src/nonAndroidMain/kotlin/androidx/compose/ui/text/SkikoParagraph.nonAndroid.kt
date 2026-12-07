/*
 * Copyright 2023 The Android Open Source Project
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

@file:OptIn(InternalComposeUiApi::class)

package androidx.compose.ui.text

import org.jetbrains.skia.Rect as SkRect
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.text.platform.SkikoParagraphIntrinsics
import androidx.compose.ui.text.platform.cursorHorizontalPosition
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.isUnspecified
import org.jetbrains.skia.FontMetrics
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.paragraph.Direction
import org.jetbrains.skia.paragraph.LineMetrics
import org.jetbrains.skia.paragraph.RectHeightMode
import org.jetbrains.skia.paragraph.RectWidthMode
import org.jetbrains.skia.paragraph.TextBox
import org.jetbrains.skia.paragraph.Paragraph as SkParagraph

internal class SkikoParagraph(
    private val paragraphIntrinsics: SkikoParagraphIntrinsics,
    val maxLines: Int,
    private val overflow: TextOverflow,
    val constraints: Constraints
) : PlatformParagraph {
    private val layouter = paragraphIntrinsics.layouter().apply {
        setParagraphStyle(maxLines, ellipsis)
    }

    internal val defaultFont
        get() = layouter.defaultFont

    private val bulletPainter =
        if (layouter.bullets.isEmpty()) null else SkikoBulletPainter(layouter)

    /**
     * Paragraph isn't always immutable, it could be changed via [paint] method without
     * rerunning layout
     */
    private var paragraph: SkParagraph = layouter.layoutParagraph(
        width = width
    )
        set(value) {
            field = value
            _lineMetrics = null
            _lineBounds = null
        }

    init {
        require(constraints.minHeight == 0 && constraints.minWidth == 0) {
            "Setting Constraints.minWidth and Constraints.minHeight is not supported, " +
                "these should be the default zero values instead."
        }
        require(maxLines >= 1) { "maxLines should be greater than 0" }

        // Size is not known until layout is complete but to apply it, we need to re-create
        // skia's paragraph :'(
        // layouter might use cached instance if no [ShaderBrush] was applied.
        layouter.setBrushSize(Size(width, height))
        paragraph = layouter.layoutParagraph(width)

        // Ellipsize if there's not enough vertical space to fit all lines. Because this only makes
        // sense for end ellipsis because start/middle only works for a single line.
        if (overflow == TextOverflow.Ellipsis
            && paragraph.height > constraints.maxHeight
            && maxLines > 1
        ) {
            val calculatedMaxLines =
                numberOfLinesThatFitMaxHeight(constraints.maxHeight)
            if (calculatedMaxLines >= 0 && calculatedMaxLines != maxLines) {
                layouter.setParagraphStyle(
                    // When we can't fully fit even a single line, measure with one line anyway.
                    // This will allow to have an ellipsis on that single line. If we measured
                    // with 0 maxLines, it would measure all lines with no ellipsis even though
                    // the first line might be partially visible
                    maxLines = calculatedMaxLines.coerceAtLeast(1),
                    ellipsis = ellipsis
                )
                paragraph = layouter.layoutParagraph(width)
            }
        }
    }

    // TODO(https://youtrack.jetbrains.com/issue/CMP-6716): Properly support Middle/Start ellipsis
    private val ellipsis: String
        get() = if (overflow in listOf(
                TextOverflow.Ellipsis,
                TextOverflow.MiddleEllipsis,
                TextOverflow.StartEllipsis,
            )
        ) "\u2026" else ""

    private val text: String
        get() = paragraphIntrinsics.text

    /**
     * Maps offsets between [text] and the text of [paragraph], which differ when there are
     * placeholders.
     *
     * Note that all the offsets [SkikoParagraph] receives and returns, including the ones in
     * [lineMetrics], are in [text]; they must be mapped when passed to or received from
     * [paragraph].
     */
    private val offsetMapping
        get() = layouter.offsetMapping

    override val width: Float
        get() = constraints.maxWidth.toFloat()

    override val height: Float
        get() = paragraph.height

    override val minIntrinsicWidth: Float
        get() = paragraphIntrinsics.minIntrinsicWidth

    override val maxIntrinsicWidth: Float
        get() = paragraphIntrinsics.maxIntrinsicWidth

    override val firstBaseline: Float
        get() = lineMetrics.firstOrNull()?.run { baseline.toFloat() } ?: 0f

    override val lastBaseline: Float
        get() = lineMetrics.lastOrNull()?.run { baseline.toFloat() } ?: 0f

    override val didExceedMaxLines: Boolean
        get() = paragraph.didExceedMaxLines()

    override val lineCount: Int
        // workaround for https://bugs.chromium.org/p/skia/issues/detail?id=11321
        // workaround for invalid paragraph layout result
        get() = if (text == "" || paragraph.lineNumber < 1) {
            1
        } else {
            paragraph.lineNumber
        }

    override val placeholderRects: List<Rect?>
        get() =
            paragraph.rectsForPlaceholders.map {
                it.rect.toComposeRect()
            }

    /**
     * Returns the boxes of the given range of [text] in [paragraph].
     *
     * A placeholder partially covered by a non-empty range is included in it.
     */
    private fun getRectsForRange(
        start: Int,
        end: Int,
        rectHeightMode: RectHeightMode,
        rectWidthMode: RectWidthMode
    ): Array<TextBox> = paragraph.getRectsForRange(
        offsetMapping.toSkia(start),
        offsetMapping.toSkia(end, roundUp = end > start),
        rectHeightMode,
        rectWidthMode
    )

    /** Returns the offset in [text] of the glyph at the given coordinates in [paragraph]. */
    private fun getGlyphPositionAtCoordinate(x: Float, y: Float): Int =
        offsetMapping.toCompose(paragraph.getGlyphPositionAtCoordinate(x, y).position)

    /** Returns [paragraph]'s word boundary at the given offset, with offsets in [text]. */
    private fun getParagraphWordBoundary(offset: Int): TextRange {
        val range = paragraph.getWordBoundary(offsetMapping.toSkia(offset))
        return TextRange(offsetMapping.toCompose(range.start), offsetMapping.toCompose(range.end))
    }

    override fun getPathForRange(start: Int, end: Int): Path {
        require(start in 0..end && end <= text.length) {
            "start($start) or end($end) is out of range [0..${text.length}]," +
                " or start > end!"
        }

        val boxes = getRectsForRange(
            start,
            end,
            RectHeightMode.MAX,
            RectWidthMode.TIGHT
        )
        val pathBuilder = PathBuilder()
        for (b in boxes) {
            pathBuilder.addRect(b.rect.left, b.rect.top, b.rect.right, b.rect.bottom)
        }
        return pathBuilder.detach().asComposePath()
    }

    override fun getCursorRect(offset: Int): Rect {
        checkOffsetIsValid(offset)
        val horizontal = getHorizontalPosition(offset, true)
        val line = lineMetricsForOffset(offset)!!

        // workaround for https://bugs.chromium.org/p/skia/issues/detail?id=11321 :(
        // Otherwise it shows a big cursor on a new empty line https://youtrack.jetbrains.com/issue/CMP-1895
        // workaround oversized cursor metrics on the trailing empty line after '\n'
        // Skia includes the final newline in this line's text range
        val isNewEmptyLine = offset == text.length &&
            line.startIndex == offset - 1 &&
            text[line.startIndex] == '\n'
        val metrics = defaultFont.metrics

        val asc = line.ascent.let {
            if (isNewEmptyLine) {
                val ascent = -metrics.ascent.toDouble()
                it.coerceAtMost(ascent)
            } else {
                it
            }
        }
        val desc = line.descent.let {
            if (isNewEmptyLine) {
                val descent = metrics.descent.toDouble()
                it.coerceAtMost(descent)
            } else {
                it
            }
        }

        return Rect(
            horizontal,
            (line.baseline - asc).toFloat(),
            horizontal,
            (line.baseline + desc).toFloat()
        )
    }

    override fun getLineLeft(lineIndex: Int): Float =
        lineMetrics.getOrNull(lineIndex)?.left?.toFloat() ?: 0f

    override fun getLineRight(lineIndex: Int): Float =
        lineMetrics.getOrNull(lineIndex)?.right?.toFloat() ?: 0f

    override fun getLineTop(lineIndex: Int) =
        if (lineIndex in lineMetrics.indices) lineBounds[lineIndex] else 0f

    override fun getLineBottom(lineIndex: Int) =
        if (lineIndex in lineMetrics.indices) lineBounds[lineIndex + 1] else 0f

    override fun getLineAscent(lineIndex: Int): Float =
        -(lineMetrics.getOrNull(lineIndex)?.ascent?.toFloat() ?: 0f)

    override fun getLineBaseline(lineIndex: Int): Float =
        lineMetrics.getOrNull(lineIndex)?.baseline?.toFloat() ?: 0f

    override fun getLineDescent(lineIndex: Int): Float =
        lineMetrics.getOrNull(lineIndex)?.descent?.toFloat() ?: 0f

    private fun lineMetricsForOffset(offset: Int): LineMetrics? =
        if (offset in 0..text.length) {
            lineMetrics.binarySearchFirstMatchingOrLast {
                offset < it.endIncludingNewline
            }
        } else null

    override fun getLineHeight(lineIndex: Int) =
        lineMetrics.getOrNull(lineIndex)?.height?.toFloat() ?: 0f

    override fun getLineWidth(lineIndex: Int) =
        lineMetrics.getOrNull(lineIndex)?.width?.toFloat() ?: 0f

    override fun getLineStart(lineIndex: Int) =
        lineMetrics.getOrNull(lineIndex)?.startIndex ?: 0

    override fun getLineEnd(lineIndex: Int, visibleEnd: Boolean): Int {
        val metrics = lineMetrics.getOrNull(lineIndex) ?: return 0
        return if (visibleEnd) {
            // workarounds for https://bugs.chromium.org/p/skia/issues/detail?id=11321 :(
            // we are waiting for fixes
            if (lineIndex > 0 && metrics.startIndex < lineMetrics[lineIndex - 1].endIndex) {
                metrics.endIndex
            } else if (
                metrics.startIndex < text.length &&
                text[metrics.startIndex] == '\n'
            ) {
                metrics.startIndex
            } else {
                metrics.endExcludingWhitespaces
            }
        } else {
            metrics.endIndex
        }
    }

    // TODO: Won't be correct after CMP-6716
    override fun isLineEllipsized(lineIndex: Int): Boolean =
        ellipsis.isNotEmpty() && lineIndex == lineCount - 1 && didExceedMaxLines

    override fun getLineForOffset(offset: Int) =
        when {
            offset < 0 -> 0
            offset > text.length -> lineCount - 1
            else -> lineMetricsForOffset(offset)!!.lineNumber
        }

    override fun getLineForVerticalPosition(vertical: Float): Int {
        return getLineMetricsForVerticalPosition(vertical)?.lineNumber ?: 0
    }

    private fun getLineMetricsForVerticalPosition(vertical: Float): LineMetrics? {
        val lineMetrics = lineMetrics
        if (lineMetrics.isEmpty()) return null
        val lineBounds = lineBounds

        // The first line whose bottom is below the position, or the last line
        var low = 0
        var high = lineMetrics.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (vertical < lineBounds[middle + 1]) {
                high = middle
            } else {
                low = middle + 1
            }
        }
        return lineMetrics[low]
    }

    override fun getHorizontalPosition(offset: Int, usePrimaryDirection: Boolean): Float {
        val prevBox = getBoxBackwardByOffset(offset)
        val nextBox = getBoxForwardByOffset(offset)
        val isRtl = paragraphIntrinsics.textDirection == ResolvedTextDirection.Rtl
        val isLtr = !isRtl
        return when {
            prevBox == null && nextBox == null -> getAlignedStartingPosition(isRtl)
            prevBox == null -> nextBox!!.cursorHorizontalPosition(true)
            nextBox == null -> prevBox.cursorHorizontalPosition()
            nextBox.direction == prevBox.direction -> nextBox.cursorHorizontalPosition(true)
            isLtr && prevBox.direction == Direction.LTR -> nextBox.cursorHorizontalPosition(opposite = true)
            isRtl && prevBox.direction == Direction.RTL -> nextBox.cursorHorizontalPosition(opposite = true)
            // BiDi transition offset, we need to resolve ambiguity with usePrimaryDirection
            // for details see comment for MultiParagraph.getHorizontalPosition
            usePrimaryDirection -> prevBox.cursorHorizontalPosition()
            else -> nextBox.cursorHorizontalPosition(true)
        }
    }

    private fun getAlignedStartingPosition(isRtl: Boolean): Float =
        when (layouter.textStyle.textAlign) {
            TextAlign.Left -> 0f
            TextAlign.Right -> width
            TextAlign.Center -> width / 2
            TextAlign.Start -> if (isRtl) width else 0f
            TextAlign.End -> if (isRtl) 0f else width
            else -> 0f
        }

    private var _lineMetrics: Array<LineMetrics>? = null
    private val lineMetrics: Array<LineMetrics>
        get() {
            val lineMetrics = _lineMetrics ?: receiveLineMetrics().also {
                _lineMetrics = it
            }
            return lineMetrics
        }

    private var _lineBounds: FloatArray? = null

    /**
     * The top of every line, followed by the bottom of the last one.
     *
     * Skia stacks the lines by their height, which it rounds to whole pixels, so these tile the
     * paragraph. A line's ascent and descent can't be used for this: they are those of its text,
     * and Skia may give the line more room than that, or less on a first or last line that is
     * trimmed.
     */
    private val lineBounds: FloatArray
        get() = _lineBounds ?: computeLineBounds().also {
            _lineBounds = it
        }

    private fun computeLineBounds(): FloatArray {
        val lineMetrics = lineMetrics
        val bounds = FloatArray(lineMetrics.size + 1)
        var bottom = 0.0
        for (index in lineMetrics.indices) {
            bottom += lineMetrics[index].height
            bounds[index + 1] = bottom.toFloat()
        }
        return bounds
    }

    private fun receiveLineMetrics(): Array<LineMetrics> {
        val lineMetrics = if (text.isEmpty()) {
            layouter.emptyLineMetrics(paragraph)
        } else {
            // This getter creates a new object every time
            paragraph.lineMetrics
                // In the case of annotated text where everything is replaced by placeholders,
                // the line metrics may be empty
                .ifEmpty { layouter.emptyLineMetrics(paragraph) }
        }

        // Map the offsets from the paragraph's text to ours
        val offsetMapping = offsetMapping
        if (!offsetMapping.isIdentity) {
            for (i in lineMetrics.indices) {
                val line = lineMetrics[i]
                lineMetrics[i] = line.copy(
                    startIndex = offsetMapping.toCompose(line.startIndex),
                    endIndex = offsetMapping.toCompose(line.endIndex),
                    endExcludingWhitespaces = offsetMapping.toCompose(line.endExcludingWhitespaces),
                    endIncludingNewline = offsetMapping.toCompose(line.endIncludingNewline),
                )
            }
        }

        val fontMetrics = defaultFont.metrics
        lineMetrics[0] = lineMetrics[0]
            .trimFirstAscent(fontMetrics, layouter.textStyle)
        lineMetrics[lineMetrics.size - 1] = lineMetrics[lineMetrics.size - 1]
            .trimLastDescent(fontMetrics, layouter.textStyle)

        return lineMetrics
    }

    private fun getBoxForwardByOffset(offset: Int): TextBox? {
        if (offset !in 0..text.length) return null
        var to = offset + 1 // TODO: Use unicode code points (CodePoint.charCount() instead of +1)
        while (to <= text.length) {
            val box = getRectsForRange(
                offset, to,
                RectHeightMode.STRUT, RectWidthMode.TIGHT
            ).firstOrNull()
            if (box != null) {
                return box
            }
            to += 1 // TODO: Use unicode code points (CodePoint.charCount() instead of +1)
        }
        return null
    }

    private fun getBoxBackwardByOffset(offset: Int, end: Int = offset): TextBox? {
        if (offset !in 0..text.length) return null
        var from = offset - 1
        val isRtl = paragraphIntrinsics.textDirection == ResolvedTextDirection.Rtl
        while (from >= 0) {
            val box = getRectsForRange(
                from, end,
                RectHeightMode.STRUT, RectWidthMode.TIGHT
            ).firstOrNull()
            when {
                (box == null) -> from -= 1
                (text[from] == '\n') -> {
                    return if (!isRtl) {
                        val bottom = box.rect.bottom + box.rect.bottom - box.rect.top
                        val rect = SkRect(0f, box.rect.bottom, 0f, bottom)
                        TextBox(rect, box.direction)
                    } else {
                        // For RTL:
                        // When cursor changes its position across lines, we apply the following rules:

                        // if '\n' is the last character, then the box should be aligned to the right:
                        // _________________abc   <- '\n' new line here
                        // ___________________|   <- cursor is in the end of the next line

                        // if '\n' is not the last, then the box should be aligned to the left of the following box:
                        // _________________abc   <- '\n' new line here
                        // _________________|qw   <- cursor is before the box ('q') following the new line

                        if (from == text.lastIndex) {
                            val bottom = box.rect.bottom + box.rect.bottom - box.rect.top
                            val rect = SkRect(width, box.rect.bottom, width, bottom)
                            TextBox(rect, box.direction)
                        } else {
                            // TODO: Use unicode code points (CodePoint.charCount() instead of +1)
                            val nextBox = getRectsForRange(
                                offset, offset + 1,
                                RectHeightMode.STRUT, RectWidthMode.TIGHT
                            ).firstOrNull() ?: return null
                            val rect = SkRect(
                                nextBox.rect.left, nextBox.rect.top,
                                nextBox.rect.left, nextBox.rect.bottom
                            )
                            TextBox(rect, nextBox.direction)
                        }
                    }
                }
                else -> return box
            }
        }
        return null
    }

    override fun getParagraphDirection(offset: Int): ResolvedTextDirection =
        // TODO: It should be position based (direction isolate for example)
        paragraphIntrinsics.textDirection

    override fun getBidiRunDirection(offset: Int): ResolvedTextDirection =
        when (getBoxForwardByOffset(offset)?.direction) {
            Direction.RTL -> ResolvedTextDirection.Rtl
            Direction.LTR -> ResolvedTextDirection.Ltr
            null -> ResolvedTextDirection.Ltr
        }

    override fun getOffsetForPosition(position: Offset): Int {
        val glyphPosition = getGlyphPositionAtCoordinate(position.x, position.y)

        // Below we apply a workaround for skiko/skia issue:
        //
        // It's expected that this method should return the glyph position that lays on the line at `position.y`.
        // When the `position` is not within the text line, glyphPosition will reference a wrong glyph (for example, the first glyph on a next line).
        // This will make the cursor go to the wrong position, not according to the coordinates of a click.
        //
        // When position.x lays beyond the left or right side of a text line,
        // `getGlyphPositionAtCoordinate` returns a wrong value.
        // This happens:
        // - in multiline text when a text block has an opposite direction than the primary paragraph direction
        // - in text with line-breaks, when clicking to the right of a text line
        //
        // Therefore, when the position.x is not within the line's left or right side,
        // we call getGlyphPositionAtCoordinate with `x` value closest to the corresponding side.
        //
        // TODO: consider fixing it in skiko

        // expectedLine is the line which lays at position.y
        val expectedLine = getLineMetricsForVerticalPosition(position.y) ?: return glyphPosition
        val isNotEmptyLine = expectedLine.startIndex < expectedLine.endIndex // a line with only whitespaces considered to be not empty

        // No need to apply the workaround if the clicked position is within the line bounds (but doesn't include whitespaces)
        if (position.x > expectedLine.left && position.x < expectedLine.right) {
            return glyphPosition
        }

        val rects = if (isNotEmptyLine) {
            // expectedLine width doesn't include whitespaces. Therefore, we look at the Rectangle representing the line
            // The line's offsets are mapped to the paragraph's text first, because "- 1" excludes
            // the last character of the line in the paragraph's text.
            val start = offsetMapping.toSkia(expectedLine.startIndex)
            val end = offsetMapping.toSkia(expectedLine.endIndex)
            paragraph.getRectsForRange(
                start = start,
                end = if (expectedLine.isHardBreak) end else end - 1,
                rectHeightMode = RectHeightMode.STRUT,
                rectWidthMode = RectWidthMode.TIGHT
            )
        } else { // the array of rects should be empty for an empty line, so no need to call `getRectsForRange`
            null
        }

        val leftX = rects?.firstOrNull()?.rect?.left ?: expectedLine.left.toFloat()
        val rightX = rects?.lastOrNull()?.rect?.right ?: expectedLine.right.toFloat()

        if (leftX == rightX) {
            return glyphPosition
        }

        var correctedGlyphPosition = glyphPosition

        if (position.x <= leftX) { // when clicked to the left of a text line
            correctedGlyphPosition = getGlyphPositionAtCoordinate(leftX + 1f, position.y)
        } else if (position.x >= rightX) { // when clicked to the right of a text line
            correctedGlyphPosition = getGlyphPositionAtCoordinate(rightX - 1f, position.y)
        }

        return correctedGlyphPosition
    }

    override fun getRangeForRect(
        rect: Rect,
        granularity: TextGranularity,
        inclusionStrategy: TextInclusionStrategy
    ): TextRange {
        // TODO(https://youtrack.jetbrains.com/issue/CMP-1255)
        return TextRange.Zero
    }

    override fun getBoundingBox(offset: Int): Rect {
        require(offset in text.indices) {
            "offset($offset) is out of bounds [0,${text.length})"
        }
        val box = getBoxForwardByOffset(offset) ?: getBoxBackwardByOffset(offset, text.length)!!
        return box.rect.toComposeRect()
    }

    override fun fillBoundingBoxes(
        range: TextRange,
        array: FloatArray,
        arrayStart: Int
    ) {
        println("Compose Multiplatform doesn't support fillBoundingBoxes` yet. " +
            "Follow https://youtrack.jetbrains.com/issue/CMP-720")
        // TODO(https://youtrack.jetbrains.com/issue/CMP-720) implement fillBoundingBoxes
    }

    override fun getWordBoundary(offset: Int): TextRange {
        checkOffsetIsValid(offset)

        // To match with Android implementation it should return:
        // - empty range if offset is between spaces
        // - previous word if offset right after that
        // - TODO: punctuation doesn't divide words
        //   NOTE: Android punctuation handling has some issues at the moment, so it doesn't clear
        //         what expected behavior is.

        // Android uses `isLetterOrDigit` for codepoints, but we have it only for chars.
        // Using `Char.isWhitespace` instead because whitespaces are not supplementary code units.
        // TODO: Replace chars to code units to make this code future proof.
        if (offset < text.length && text[offset].isWhitespace() || offset == text.length) {
            // If it's whitespace, we're sure that it's not surrogate.
            return if (offset > 0 && !text[offset - 1].isWhitespace()) {
                getParagraphWordBoundary(offset - 1)
            } else TextRange(offset, offset)
        }

        // Skia paragraph should handle unicode correctly, but it doesn't match Android behavior.
        // It uses ICU's BreakIterator under the hood, so we can use
        // `BreakIterator.makeWordInstance()` without calling skia's `getWordBoundary` at all.
        return getParagraphWordBoundary(offset)
    }

    override fun paint(
        canvas: Canvas,
        color: Color,
        shadow: Shadow?,
        textDecoration: TextDecoration?
    ) {
        paragraph = with(layouter) {
            setColor(color)
            setTextStyle(
                shadow = shadow,
                textDecoration = textDecoration
            )
            layoutParagraph(
                width = width
            )
        }
        paragraph.paint(canvas.skiaCanvas, 0.0f, 0.0f)
        bulletPainter?.paint(
            canvas = canvas,
            textDirection = paragraphIntrinsics.textDirection,
            lineMetricsForOffset = ::lineMetricsForOffset,
            color = color,
            brush = null,
            alpha = 1f
        )
    }

    @ExperimentalTextApi
    override fun paint(
        canvas: Canvas,
        color: Color,
        shadow: Shadow?,
        textDecoration: TextDecoration?,
        drawStyle: DrawStyle?,
        blendMode: BlendMode
    ) {
        paragraph = with(layouter) {
            setColor(color)
            setTextStyle(
                shadow = shadow,
                textDecoration = textDecoration
            )
            setDrawStyle(drawStyle)
            setBlendMode(blendMode)
            layoutParagraph(
                width = width
            )
        }
        paragraph.paint(canvas.skiaCanvas, 0.0f, 0.0f)
        bulletPainter?.paint(
            canvas = canvas,
            textDirection = paragraphIntrinsics.textDirection,
            lineMetricsForOffset = ::lineMetricsForOffset,
            color = color,
            brush = null,
            alpha = 1f
        )
    }

    @ExperimentalTextApi
    override fun paint(
        canvas: Canvas,
        brush: Brush,
        alpha: Float,
        shadow: Shadow?,
        textDecoration: TextDecoration?,
        drawStyle: DrawStyle?,
        blendMode: BlendMode
    ) {
        paragraph = with(layouter) {
            setBrush(
                brush = brush,
                brushSize = Size(width, height),
                alpha = alpha,
            )
            setTextStyle(
                shadow = shadow,
                textDecoration = textDecoration,
            )
            setDrawStyle(drawStyle)
            setBlendMode(blendMode)
            layoutParagraph(
                width = width
            )
        }
        paragraph.paint(canvas.skiaCanvas, 0.0f, 0.0f)
        bulletPainter?.paint(
            canvas = canvas,
            textDirection = paragraphIntrinsics.textDirection,
            lineMetricsForOffset = ::lineMetricsForOffset,
            color = Color.Unspecified,
            brush = brush,
            alpha = alpha
        )
    }

    /**
     * Check if the given offset is in the given range.
     */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun checkOffsetIsValid(offset: Int) {
        require(offset in 0..text.length) {
            "offset($offset) is out of bounds [0,${text.length}]"
        }
    }
}

private fun LineMetrics.trimFirstAscent(
    fontMetrics: FontMetrics,
    textStyle: TextStyle
): LineMetrics {
    if (textStyle.lineHeight.isUnspecified) return this
    val style = textStyle.lineHeightStyle ?: LineHeightStyle.Default
    val ascent = if (style.trim.trimsFirstLineTop) {
        -fontMetrics.ascent.toDouble()
    } else {
        ascent
    }
    return copy(ascent = ascent)
}

private fun LineMetrics.trimLastDescent(
    fontMetrics: FontMetrics,
    textStyle: TextStyle
): LineMetrics {
    if (textStyle.lineHeight.isUnspecified) return this
    val style = textStyle.lineHeightStyle ?: LineHeightStyle.Default
    val descent = if (style.trim.trimsLastLineBottom) {
        fontMetrics.descent.toDouble()
    } else {
        descent
    }
    return copy(descent = descent)
}

private fun LineMetrics.copy(
    startIndex: Int = this.startIndex,
    endIndex: Int = this.endIndex,
    endExcludingWhitespaces: Int = this.endExcludingWhitespaces,
    endIncludingNewline: Int = this.endIncludingNewline,
    isHardBreak: Boolean = this.isHardBreak,
    ascent: Double = this.ascent,
    descent: Double = this.descent,
    unscaledAscent: Double = this.unscaledAscent,
    height: Double = this.height,
    width: Double = this.width,
    left: Double = this.left,
    baseline: Double = this.baseline,
    lineNumber: Int = this.lineNumber
) = LineMetrics(
    startIndex = startIndex,
    endIndex = endIndex,
    endExcludingWhitespaces = endExcludingWhitespaces,
    endIncludingNewline = endIncludingNewline,
    isHardBreak = isHardBreak,
    ascent = ascent,
    descent = descent,
    unscaledAscent = unscaledAscent,
    height = height,
    width = width,
    left = left,
    baseline = baseline,
    lineNumber = lineNumber
)

private fun SkikoParagraph.numberOfLinesThatFitMaxHeight(maxHeight: Int): Int {
    for (lineIndex in 0 until lineCount) {
        if (getLineBottom(lineIndex) > maxHeight) return lineIndex
    }
    return lineCount
}

/**
 * Returns the first item satisfying [predicate], or the last item in the array if none satisfy it.
 *
 * Returns `null` if the array is empty.
 */
private inline fun <T> Array<out T>.binarySearchFirstMatchingOrLast(
    crossinline predicate: (T) -> Boolean): T?
{
    if (this.isEmpty()) {
        return null
    }

    val index = this.asList().binarySearch {
        if (predicate(it)) 1 else -1
    }

    // The search will always return a negative value because the comparison never returns 0
    return this[(-index - 1).coerceAtMost(this.lastIndex)]
}
