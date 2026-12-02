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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Bullet
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import kotlin.test.Test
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

    /**
     * Shows a bullet list painted with [brush] and the default alpha of [TextStyle], which is
     * unspecified.
     */
    private fun SkikoComposeUiTest.setBulletList(itemCount: Int, bullet: Bullet, brush: Brush) {
        setContent {
            BasicText(
                text = bulletList(itemCount, bullet),
                modifier = Modifier.testTag(textTag),
                style = TextStyle(fontSize = 20.sp, brush = brush)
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
}
