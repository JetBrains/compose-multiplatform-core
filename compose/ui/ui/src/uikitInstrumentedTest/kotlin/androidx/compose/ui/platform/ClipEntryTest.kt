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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.UIKit.UIPasteboard

class ClipEntryTest {

    @Test
    fun readsHtml() = withPasteboard { pasteboard ->
        val html = "<b>Hello world</b>"
        pasteboard.items = listOf(mapOf("public.html" to html))

        val entry = assertNotNull(IosClipboard(pasteboard).getClipEntry())
        assertTrue(entry.clipMetadata.hasHtml())
        assertEquals(html, entry.readHtml())
    }

    @Test
    fun writesHtml() = withPasteboard { pasteboard ->
        val html = "<b>Hello world</b>"
        assertEquals(0L, pasteboard.numberOfItems())

        val clipboard = IosClipboard(pasteboard)
        clipboard.setClipEntry(ClipEntry.withText(plainText = "Hello World", html = html))

        assertEquals(1L, pasteboard.numberOfItems())
        assertEquals(html, pasteboard.readHtml())
    }

    @Test
    fun readsNativeUrl() = withPasteboard { pasteboard ->
        val url = "https://example.com/path"
        pasteboard.URL = NSURL.URLWithString(url)

        val entry = assertNotNull(IosClipboard(pasteboard).getClipEntry())
        assertTrue(entry.clipMetadata.hasUrl())
        assertEquals(url, entry.readUrl())
    }

    @Test
    fun writesUrl() = withPasteboard { pasteboard ->
        val url = "https://example.com/path"
        assertEquals(0L, pasteboard.numberOfItems())

        val clipboard = IosClipboard(pasteboard)
        clipboard.setClipEntry(ClipEntry.withUrl(url = url, plainText = "Example"))

        assertEquals(1L, pasteboard.numberOfItems())
        assertEquals(url, pasteboard.URL?.absoluteString)
        assertEquals("Example", pasteboard.string)
    }

    @Test
    fun clearingClipboardRemovesNativeText() = withPasteboard { pasteboard ->
        val clipboard = IosClipboard(pasteboard)
        pasteboard.string = "Example"
        assertEquals("Example", clipboard.getClipEntry()?.readPlainText())

        clipboard.setClipEntry(null)

        assertEquals(0L, pasteboard.numberOfItems())
        assertNull(clipboard.getClipEntry())
    }

    private fun withPasteboard(test: suspend (UIPasteboard) -> Unit) = runBlocking {
        val pasteboard = UIPasteboard.pasteboardWithUniqueName()
        try {
            test(pasteboard)
        } finally {
            UIPasteboard.removePasteboardWithName(pasteboard.name)
        }
    }
}
