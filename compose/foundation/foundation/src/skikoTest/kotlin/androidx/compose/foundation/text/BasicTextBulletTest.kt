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

package androidx.compose.foundation.text

import androidx.compose.foundation.assertContainsColor
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Bullet
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.IRect

@OptIn(ExperimentalTestApi::class)
class BasicTextBulletTest {

    private val textTag = "text"

    /** The bullets are painted into this margin, left of the text. */
    private val indentationPx = 40

    /** Square, so that its inside is painted with the exact color of its brush. */
    private val bullet = Bullet(
        shape = RectangleShape,
        width = 10.sp,
        height = 10.sp,
        padding = 4.sp,
    )

    // A gradient of a single color, so that the expected color doesn't depend on where a bullet is
    private val redShaderBrush = Brush.horizontalGradient(listOf(Color.Red, Color.Red))
    private val blueShaderBrush = Brush.horizontalGradient(listOf(Color.Blue, Color.Blue))

    private val translucentRed = Color.Red.copy(alpha = 0.25f)

    @Test
    fun bulletIsPaintedWithTheTextShaderBrush_singleParagraph() = runSkikoComposeUiTest {
        setBulletList(itemCount = 1, bullet = bullet, brush = redShaderBrush)

        captureLeadingMargin().assertContainsColor(Color.Red)
    }

    @Test
    fun bulletIsPaintedWithTheTextShaderBrush_multipleParagraphs() = runSkikoComposeUiTest {
        setBulletList(itemCount = 2, bullet = bullet, brush = redShaderBrush)

        captureLeadingMargin().assertContainsColor(Color.Red)
    }

    @Test
    fun bulletIsPaintedWithItsOwnBrush_whenTextIsPaintedWithShaderBrush() = runSkikoComposeUiTest {
        setBulletList(
            itemCount = 1,
            bullet = bullet.copy(brush = SolidColor(Color.Green)),
            brush = blueShaderBrush
        )

        captureLeadingMargin().assertContainsColor(Color.Green)
    }

    @Test
    fun bulletIsPaintedWithTheTextGradientAtItsPosition_rectangle() =
        assertBulletsFollowTheTextGradient(RectangleShape)

    @Test
    fun bulletIsPaintedWithTheTextGradientAtItsPosition_circle() =
        assertBulletsFollowTheTextGradient(CircleShape)

    @Test
    fun bulletIsPaintedWithTheTextGradientAtItsPosition_complexRoundedRect() =
        assertBulletsFollowTheTextGradient(RoundedCornerShape(topStart = 3.dp))

    @Test
    fun bulletIsPaintedWithTheTextGradientAtItsPosition_genericShape() =
        assertBulletsFollowTheTextGradient(
            GenericShape { size, _ -> addRect(Rect(Offset.Zero, size)) }
        )

    @Test
    fun bulletIsPaintedWithTheTextColorAlpha() = runSkikoComposeUiTest {
        setBulletList(itemCount = 1, bullet = bullet, style = TextStyle(color = translucentRed))

        captureLeadingMargin().assertMaxAlpha(translucentRed.alpha)
    }

    @Test
    fun bulletIsPaintedWithItsOwnShaderBrush_andTheTextColorAlpha() = runSkikoComposeUiTest {
        setBulletList(
            itemCount = 1,
            bullet = bullet.copy(brush = blueShaderBrush),
            style = TextStyle(color = translucentRed)
        )

        captureLeadingMargin().assertMaxAlpha(translucentRed.alpha)
    }

    @Test
    fun bulletAlphaReplacesTheTextColorAlpha() = runSkikoComposeUiTest {
        setBulletList(
            itemCount = 1,
            bullet = bullet.copy(alpha = 0.5f),
            style = TextStyle(color = translucentRed)
        )

        captureLeadingMargin().assertMaxAlpha(0.5f)
    }

    /**
     * Paints two bullet list items, with bullets of the given [shape], with a gradient that
     * switches from red to blue at a vertical edge: the first one indented far enough to have its
     * bullet right of the edge, and the second one with its bullet left of it.
     */
    private fun assertBulletsFollowTheTextGradient(shape: Shape) = runSkikoComposeUiTest {
        val gradientEdgePx = 80f
        val redThenBlue = Brush.horizontalGradient(
            0f to Color.Red, 0.5f to Color.Red, 0.5f to Color.Blue, 1f to Color.Blue,
            startX = 0f,
            endX = 2 * gradientEdgePx,
        )
        val farIndentationPx = 120
        val nearIndentationPx = 40
        lateinit var layout: TextLayoutResult
        setContent {
            BasicText(
                text = buildAnnotatedString {
                    val shapedBullet = bullet.copy(shape = shape)
                    withBulletList(indentation = farIndentationPx.sp, bullet = shapedBullet) {
                        withBulletListItem { append("Far") }
                    }
                    withBulletList(indentation = nearIndentationPx.sp, bullet = shapedBullet) {
                        withBulletListItem { append("Near") }
                    }
                },
                modifier = Modifier.testTag(textTag),
                style = TextStyle(fontSize = 20.sp, brush = redThenBlue),
                onTextLayout = { layout = it }
            )
        }

        val image = onNodeWithTag(textTag).captureToImage().asSkiaBitmap()
        fun captureLine(line: Int, fromX: Int, toX: Int): ImageBitmap {
            val top = layout.getLineTop(line).toInt()
            val bottom = layout.getLineBottom(line).toInt()
            val subset = Bitmap()
            image.extractSubset(subset, IRect.makeLTRB(fromX, top, toX, bottom))
            return subset.asComposeImageBitmap()
        }

        // Only the margins the bullets are painted into, without any of the text
        captureLine(line = 0, fromX = gradientEdgePx.toInt(), toX = farIndentationPx)
            .assertContainsColor(Color.Blue)
        captureLine(line = 1, fromX = 0, toX = nearIndentationPx)
            .assertContainsColor(Color.Red)
    }

    /**
     * Shows a bullet list painted with [brush] and the default alpha of [TextStyle], which is
     * unspecified.
     */
    private fun SkikoComposeUiTest.setBulletList(itemCount: Int, bullet: Bullet, brush: Brush) =
        setBulletList(itemCount, bullet, TextStyle(brush = brush))

    /**
     * Shows a bullet list painted with [style]. Wider than the text, as on the web, Skia drops the
     * indentation, and the text overlaps the bullets, when the text is exactly as wide as it.
     */
    private fun SkikoComposeUiTest.setBulletList(itemCount: Int, bullet: Bullet, style: TextStyle) {
        setContent {
            BasicText(
                text = bulletList(itemCount, bullet),
                modifier = Modifier.testTag(textTag).fillMaxWidth(),
                style = style.copy(fontSize = 20.sp)
            )
        }
    }

    private fun bulletList(itemCount: Int, bullet: Bullet): AnnotatedString =
        buildAnnotatedString {
            withBulletList(indentation = indentationPx.sp, bullet = bullet) {
                repeat(itemCount) { index ->
                    withBulletListItem { append("Item $index") }
                }
            }
        }

    /** Captures the margin the bullets are painted into, without any of the text. */
    private fun SkikoComposeUiTest.captureLeadingMargin(): ImageBitmap {
        val image = onNodeWithTag(textTag).captureToImage().asSkiaBitmap()
        val margin = Bitmap()
        image.extractSubset(margin, IRect.makeXYWH(0, 0, indentationPx, image.height))
        return margin.asComposeImageBitmap()
    }

    /**
     * Asserts that the most opaque pixel has the [expected] alpha: that something is painted, and
     * with that alpha.
     */
    private fun ImageBitmap.assertMaxAlpha(expected: Float) {
        val pixels = toPixelMap()
        var maxAlpha = 0f
        for (x in 0 until width) {
            for (y in 0 until height) {
                maxAlpha = maxOf(maxAlpha, pixels[x, y].alpha)
            }
        }
        assertEquals(expected, maxAlpha, absoluteTolerance = 0.02f)
    }
}
