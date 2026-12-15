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

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.IOException
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AwtClipEntryTest {
    @Test
    fun factoryExposesRepresentationsToAwt() {
        val url = "https://example.com"
        val html = "<b>Example</b>"
        val data = ClipEntry.withUrl(url, "Example", html).asAwtTransferable!!

        assertEquals("Example", data.getTransferData(DataFlavor.stringFlavor))
        assertEquals(html, data.getTransferData(DataFlavor.fragmentHtmlFlavor))
        assertEquals(url, data.getTransferData(DataFlavor("text/uri-list;class=java.lang.String")))
    }

    @Test
    fun metadataDoesNotRequestData() {
        val entry = entry(DataFlavor.imageFlavor) { error("Unexpected read") }

        assertFalse(entry.clipMetadata.hasText())
        assertFalse(entry.clipMetadata.hasPlainText())
        assertFalse(entry.clipMetadata.hasHtml())
        assertFalse(entry.clipMetadata.hasUrl())
    }

    @Test
    fun failedPlainTextFallsBackToHtml() = runTest {
        val html = DataFlavor("text/html;class=java.io.Reader")
        val entry = entry(DataFlavor.stringFlavor, html) {
            if (it == DataFlavor.stringFlavor) throw IOException()
            "<br>".reader()
        }

        assertTrue(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasHtml())
        assertNull(entry.readPlainText())
        assertEquals("<br>", entry.readText())
    }

    @Test
    fun uriListReturnsFirstUrl() = runTest {
        val entry = entry(DataFlavor("text/uri-list;class=java.lang.String")) {
            "# comment\r\n\r\nhttps://example.com/1\r\nhttps://example.com/2"
        }

        assertFalse(entry.clipMetadata.hasPlainText())
        assertTrue(entry.clipMetadata.hasUrl())
        assertNull(entry.readPlainText())
        assertEquals("https://example.com/1", entry.readText())
    }

    @Test
    fun readsNativeUrl() = runTest {
        val entry = entry(DataFlavor(URL::class.java, "URL")) { URL("https://example.com") }

        assertTrue(entry.clipMetadata.hasText())
        assertTrue(entry.clipMetadata.hasUrl())
        assertEquals("https://example.com", entry.readUrl())
    }

    private fun entry(vararg flavors: DataFlavor, read: (DataFlavor) -> Any): ClipEntry =
        ClipEntry(object : Transferable {
            override fun getTransferDataFlavors(): Array<out DataFlavor> = flavors
            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in flavors
            override fun getTransferData(flavor: DataFlavor): Any = read(flavor)
        })
}
