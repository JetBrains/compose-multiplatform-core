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

import androidx.compose.ui.text.SkikoComposeTestBase
import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.FontStyle
import org.jetbrains.skiko.kotlinBackend
import org.jetbrains.skiko.loadBytesFromPath

class FontCacheTest : SkikoComposeTestBase() {

    @Test
    fun registeringTypefaceRefreshesCachedFamilyLookup() = runTest {
        val cache = FontCache()
        val first = assertNotNull(cache.loadPlatformTypes(FontFamily.SansSerif).typeface)
        val second = if (kotlinBackend.isWeb()) {
            // Web can map both generic families to the same embedded font.
            loadTypeface(Font("Sample", loadBytesFromPath("/sample_font.ttf")))
        } else {
            assertNotNull(cache.loadPlatformTypes(FontFamily.Monospace).typeface)
        }
        assertNotEquals(first.uniqueId, second.uniqueId)

        val aliases = arrayOf("First test family", "Second test family")
        fun lookupIds() = cache.fonts.findTypefaces(aliases, FontStyle.NORMAL).map {
            assertNotNull(it).uniqueId
        }

        // Register one family first to prevent Skia from falling back to the default font.
        cache.loadPlatformTypes(FontFamily(Typeface(first, aliases[0])))
        assertEquals(listOf(first.uniqueId), lookupIds())

        cache.loadPlatformTypes(FontFamily(Typeface(second, aliases[1])))
        assertEquals(listOf(first.uniqueId, second.uniqueId), lookupIds())
    }
}
