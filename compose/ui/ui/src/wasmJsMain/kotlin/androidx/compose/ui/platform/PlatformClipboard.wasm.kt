/*
 * Copyright 2025 The Android Open Source Project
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

@file:OptIn(ExperimentalWasmJsInterop::class)

package androidx.compose.ui.platform

import androidx.compose.ui.text.AnnotatedString
import kotlin.getValue
import kotlin.js.Promise
import kotlinx.coroutines.await

private val browserClipboard by lazy {
    getW3CClipboard()
}

@Suppress("DEPRECATION")
private class WasmPlatformClipboardManager : ClipboardManager {
    // Clipboard.readText() is async; no synchronous access on Web.
    override fun getText(): AnnotatedString? = null

    override fun setText(annotatedString: AnnotatedString) {
         if (isFallbackWriteTextApiAvailable) {
             browserClipboard.writeText(annotatedString.text)
        }
    }

    // Clipboard.readText() is async; no synchronous access on Web.
    override fun hasText(): Boolean = false

    override fun getClip(): ClipEntry? = null

    @Suppress("GetterSetterNames")
    override fun setClip(clipEntry: ClipEntry?) = Unit
}

private class WasmPlatformClipboard : Clipboard {
    init {
        if (!isSecureContext) {
            warn("Clipboard API is not available in insecure contexts.")
        } else if (!isFallbackWriteTextApiAvailable) {
            warn("The browser doesn't support Clipboard.read(), Clipboard.write() and Clipboard.writeText()")
        } else if (!isFullClipboardApiSupported) {
            warn("The browser doesn't support Clipboard.read() and Clipboard.write()")
        }
    }

    private val emptyClipboardItems = emptyArray<ClipboardItem>().toJsArray()

    override suspend fun getClipEntry(): ClipEntry? {
        if (!isFullClipboardApiSupported) {
            warn("The browser doesn't support Clipboard.read()")
            return null
        }

        val items = nativeClipboard.read().catch {
            // The most common reason is that the permission was denied
            println("Failed to read from Clipboard: $it")
            emptyClipboardItems
        }.await<JsArray<ClipboardItem>>()
        return ClipEntry(items)
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        when {
            isFullClipboardApiSupported -> if (clipEntry == null) {
                // clear the clipboard
                nativeClipboard.write(createClipboardItems("", null, null)).await<Any?>()
            } else {
                nativeClipboard.write(clipEntry.clipboardItems).await<Any?>()
            }
            isFallbackWriteTextApiAvailable -> {
                val text = clipEntry?.fallbackPlainText ?: ""
                nativeClipboard.writeText(text).await<Any?>()
            }
            else -> warn("The browser doesn't support Clipboard.write() and Clipboard.writeText()")
        }
    }

    override val nativeClipboard: NativeClipboard
        get() = browserClipboard
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = WasmPlatformClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = WasmPlatformClipboard()

internal actual suspend fun Promise<JsString>.awaitText(): String = await<JsString>().toString()

private fun warn(text: String) {
    js("console.warn(text)")
}
