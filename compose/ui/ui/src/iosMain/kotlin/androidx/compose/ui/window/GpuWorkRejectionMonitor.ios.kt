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

package androidx.compose.ui.window

import kotlinx.atomicfu.atomic
import platform.Foundation.NSMakeRange
import platform.Metal.MTLBufferProtocol
import platform.Metal.MTLCommandBufferProtocol
import platform.Metal.MTLCommandBufferStatusError
import platform.Metal.MTLDeviceProtocol
import platform.Metal.MTLResourceStorageModePrivate
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Detects frames whose GPU work was refused, so the Skia context that recorded them can be
 * replaced. See https://youtrack.jetbrains.com/issue/CMP-5978
 *
 * Compose can still render while the app is in the background: any invalidation marks the layer
 * for display and Core Animation draws it on its next commit, and the system re-renders the app
 * for its light and dark app switcher snapshots. Most of that is allowed, but once iOS revokes
 * GPU access from a backgrounded app, command buffers fail with
 * `MTLCommandBufferErrorNotPermitted`. Skia does not observe that failure: glyph and path atlas
 * uploads it submitted are considered done, and text and vector paths draw from empty atlas
 * entries for as long as that context lives. Recomposition does not help; only a new context does.
 *
 * Rendering is not skipped in the background (snapshots need it). Instead, every "Present" command
 * buffer is observed. It is committed on the same queue right after the Skia work of the frame, so
 * it is refused under the same conditions. When one fails, the redrawer recreates its context
 * before the next frame ([consumeRejection]) and [onRejected] asks the owner for that frame once
 * the app can render again.
 */
internal class GpuWorkRejectionMonitor(device: MTLDeviceProtocol) {
    /**
     * Called on the main thread after a frame's GPU work failed. Called again only after
     * [consumeRejection] picked the previous failure up.
     */
    var onRejected: () -> Unit = {}

    private val hasRejectedWork = atomic(false)

    /**
     * The "Present" command buffer has no encoded work of its own. A 4 byte fill makes sure it is
     * submitted to the GPU and fails like the Skia command buffers do, rather than completing as an
     * empty buffer would.
     */
    private val canaryBuffer: MTLBufferProtocol? =
        device.newBufferWithLength(CANARY_LENGTH, MTLResourceStorageModePrivate)

    /**
     * Encodes the canary into [commandBuffer] and observes its completion. Must be called before
     * the command buffer is committed.
     */
    fun observe(commandBuffer: MTLCommandBufferProtocol) {
        canaryBuffer?.let { canary ->
            commandBuffer.blitCommandEncoder()?.apply {
                label = "GpuWorkRejectionMonitor canary"
                fillBuffer(canary, NSMakeRange(0u, CANARY_LENGTH), 0u)
                endEncoding()
            }
        }
        commandBuffer.addCompletedHandler { buffer ->
            if (buffer?.status == MTLCommandBufferStatusError &&
                hasRejectedWork.compareAndSet(expect = false, update = true)
            ) {
                dispatch_async(dispatch_get_main_queue()) { onRejected() }
            }
        }
    }

    /**
     * Returns `true` once per failure: the caller must recreate its Skia context before encoding
     * the next frame.
     */
    fun consumeRejection(): Boolean = hasRejectedWork.compareAndSet(expect = true, update = false)

    private companion object {
        const val CANARY_LENGTH = 4uL
    }
}
