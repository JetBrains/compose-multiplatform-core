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

package androidx.compose.ui.text.platform

import androidx.compose.runtime.InternalComposeApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.text.SkikoComposeTestBase
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.SkiaFontLoader
import androidx.compose.ui.text.font.createPlatformFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.jetbrains.skiko.loadBytesFromPath

@OptIn(InternalComposeApi::class, InternalComposeUiApi::class)
class FallbackFontTest : SkikoComposeTestBase() {

    @Test
    fun preloadingFallbackFontResolvesMissingGlyphOnRelayout() = runTest {
        val font = Font("Sample", loadBytesFromPath("/sample_font.ttf"))
        val resolver = createPlatformFontFamilyResolver(SkiaFontLoader())
        val intrinsics = SkikoParagraphIntrinsics(
            text = "𝄞",
            style = TextStyle.Default,
            annotations = emptyList(),
            placeholders = emptyList(),
            density = Density(1f),
            fontFamilyResolver = resolver,
            defaultLocaleList = LocaleList.current
        )
        val layouter = intrinsics.layouter()
        fun unresolved() = layouter.layoutParagraph(100f).unresolvedCodepoints

        assertContentEquals(intArrayOf(0x1D11E), unresolved())
        assertFalse(intrinsics.hasStaleResolvedFonts)

        resolver.preload(FontFamily(font))
        WebUnresolvedSymbolsRegistry.onNewFontInstalled()

        assertTrue(intrinsics.hasStaleResolvedFonts)
        assertContentEquals(intArrayOf(), unresolved())
    }
}
