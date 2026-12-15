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

package androidx.compose.ui.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import platform.UIKit.UIPasteboard

class IosClipEntryTest {
    @Test
    fun pasteboardKeepsRepresentationsTogetherAndInvalidatesStaleEntries() = runBlocking {
        val pasteboard = UIPasteboard.pasteboardWithUniqueName()
        try {
            val clipboard = IosClipboard(pasteboard)
            val url = "https://example.com"
            val html = "<b>Café</b>"
            clipboard.setClipEntry(ClipEntry.withUrl(url, "Café", html))

            assertEquals(1L, pasteboard.numberOfItems())
            val entry = assertNotNull(clipboard.getClipEntry())
            assertTrue(entry.clipMetadata.hasPlainText())
            assertTrue(entry.clipMetadata.hasHtml())
            assertTrue(entry.clipMetadata.hasUrl())
            assertEquals("Café", entry.readText())
            assertEquals(html, entry.readHtml())
            assertEquals(url, entry.readUrl())

            pasteboard.string = "replacement"
            assertNull(entry.readText())
        } finally {
            UIPasteboard.removePasteboardWithName(pasteboard.name)
        }
    }
}
