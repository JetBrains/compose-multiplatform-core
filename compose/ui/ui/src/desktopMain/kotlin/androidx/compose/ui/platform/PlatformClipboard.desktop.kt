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

package androidx.compose.ui.platform

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.AnnotatedString
import java.awt.HeadlessException
import java.awt.Toolkit
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

actual typealias NativeClipboard = Any

private val systemClipboard by lazy {
    try {
        Toolkit.getDefaultToolkit().systemClipboard
    } catch (_: HeadlessException) {
        null
    }
}

@Deprecated(
    "Use AwtPlatformClipboard instead, which supports suspend functions.",
    ReplaceWith("AwtPlatformClipboard", "androidx.compose.ui.platform.AwtPlatformClipboard"),
)
@Suppress("DEPRECATION")
internal class AwtClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? =
        getClipboardText()?.let { AnnotatedString(it) }

    override fun setText(annotatedString: AnnotatedString) {
        setClipboardText(annotatedString.text)
    }

    override fun hasText(): Boolean = !getClipboardText().isNullOrEmpty()

    override fun getClip(): ClipEntry? = null

    @Suppress("GetterSetterNames")
    override fun setClip(clipEntry: ClipEntry?) = Unit

    private fun setClipboardText(text: String) {
        systemClipboard?.setContents(StringSelection(text), null)
    }

    private fun getClipboardText(): String? {
        return try {
            systemClipboard?.getData(DataFlavor.stringFlavor) as String?
        } catch (_: UnsupportedFlavorException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}

internal class AwtPlatformClipboard internal constructor() : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? {
        val transferable = try {
            systemClipboard?.getContents(null)
        } catch (_: IllegalStateException) {
            null
        }
        if (transferable == null) return null

        val flavors = transferable.transferDataFlavors
        if (flavors?.size == 0) return null

        return ClipEntry(transferable)
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val transferable = clipEntry?.asAwtTransferable
        try {
            systemClipboard?.setContents(
                /* contents = */ transferable ?: EmptyTransferable,
                /* owner = */ transferable as? ClipboardOwner,
            )
        } catch (_: IllegalStateException) { }  // thrown when clipboard is unavailable
    }

    /**
     * Provides an instance of a platform clipboard.
     * The actual implementation may vary depending on the underlying GUI toolkit.
     * See [awtClipboard] to access [java.awt.datatransfer.Clipboard].
     */
    override val nativeClipboard: NativeClipboard
        get() = systemClipboard ?: NoClipboard
}

/**
 * The object returned as the [NativeClipboard] when [AwtPlatformClipboard.nativeClipboard] is null.
 */
private data object NoClipboard

/**
 * Returns [java.awt.datatransfer.Clipboard] instance if it's available, or null otherwise.
 */
@Suppress("DEPRECATION")
@ExperimentalComposeUiApi
val Clipboard.awtClipboard: java.awt.datatransfer.Clipboard?
    get() = nativeClipboard as? java.awt.datatransfer.Clipboard

/**
 * A wrapper for a platform clip entry instance which can be used to access
 * or set the Clipboard content. The actual implementation may vary
 * depending on the underlying GUI toolkit and on the actual implementation
 * of Clipboard.nativeClipboard.
 *
 * See [asAwtTransferable] to access [Transferable].
 */
actual class ClipEntry
@ExperimentalComposeUiApi
constructor(
    @property:ExperimentalComposeUiApi
    val nativeClipEntry: Any
) {
    // TODO: https://youtrack.jetbrains.com/issue/CMP-1260
    actual val clipMetadata: ClipMetadata
        get() = ClipMetadata()

    // TODO(Merge) Major, Implement after merging 437520c6f81b48618204661cefa664e599147763
    // Implement clipboard metadata inspection and HTML/URL support for desktop.
    // Until then metadata is false, HTML/URL reads return null, and factories create empty entries.
    actual suspend fun readText(): String? = readPlainText()

    actual suspend fun readPlainText(): String? {
        val transferable = asAwtTransferable ?: return null
        if (!transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return null

        return withContext(Dispatchers.IO) {
            try {
                transferable.getTransferData(DataFlavor.stringFlavor) as? String
            } catch (_: IOException) {
                null
            } catch (_: UnsupportedFlavorException) {
                null
            }
        }
    }

    actual suspend fun readHtml(): String? = null

    actual suspend fun readUrl(): String? = null

    actual companion object {
        @Suppress("UNUSED_PARAMETER")
        actual fun withText(plainText: String, html: String?): ClipEntry =
            ClipEntry(EmptyTransferable)

        @Suppress("UNUSED_PARAMETER")
        actual fun withUrl(url: String, plainText: String, html: String?): ClipEntry =
            ClipEntry(EmptyTransferable)
    }
}

/**
 * Returns a [Transferable] instance if the [ClipEntry.nativeClipEntry]
 * type is [Transferable]. Otherwise, it returns null.
 */
@ExperimentalComposeUiApi
val ClipEntry.asAwtTransferable: Transferable?
    get() = nativeClipEntry as? Transferable

private object EmptyTransferable : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> {
        return emptyArray()
    }

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = false

    override fun getTransferData(flavor: DataFlavor?): Any {
        throw UnsupportedFlavorException(flavor)
    }
}

@Suppress("DEPRECATION")
internal actual fun createPlatformClipboardManager(): ClipboardManager = AwtClipboardManager()

internal actual fun createPlatformClipboard(): Clipboard = AwtPlatformClipboard()

