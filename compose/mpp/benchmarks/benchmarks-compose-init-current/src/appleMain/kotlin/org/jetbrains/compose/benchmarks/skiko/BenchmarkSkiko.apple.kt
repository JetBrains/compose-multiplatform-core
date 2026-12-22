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

package org.jetbrains.compose.benchmarks.skiko

import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import org.jetbrains.skia.Surface
import org.jetbrains.skia.gpu.makeMetalContext
import org.jetbrains.skia.gpu.makeMetalTexture
import org.jetbrains.skia.impl.use
import org.jetbrains.skiko.ExperimentalSkikoApi
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.Metal.MTLPixelFormatBGRA8Unorm
import platform.Metal.MTLTextureDescriptor
import platform.Metal.MTLTextureType2D
import platform.Metal.MTLTextureUsageRenderTarget
import platform.Metal.MTLTextureUsageShaderRead
import platform.Metal.MTLTextureUsageShaderWrite

import org.jetbrains.compose.benchmarks.AppleGraphicsContextConfiguration
import org.jetbrains.compose.benchmarks.GraphicsContext

internal actual fun initNonJvmGraphicsContext() {
    AppleGraphicsContextConfiguration.getAppleGraphicsContext = { AppleGraphicsContext() }
}

@OptIn(ExperimentalForeignApi::class, ExperimentalSkikoApi::class)
private class AppleGraphicsContext : GraphicsContext {
    private val device = MTLCreateSystemDefaultDevice() ?: throw IllegalStateException("Can't create MTLDevice")
    private val commandQueue = device.newCommandQueue() ?: throw IllegalStateException("Can't create MTLCommandQueue")
    private val gpuContext = makeMetalContext(device.objcPtr(), commandQueue.objcPtr())

    override suspend fun <T> withSurface(width: Int, height: Int, action: suspend (Surface) -> T): T {
        val descriptor = MTLTextureDescriptor()
        descriptor.width = width.toULong()
        descriptor.height = height.toULong()
        descriptor.usage = MTLTextureUsageShaderRead or MTLTextureUsageShaderWrite or MTLTextureUsageRenderTarget
        descriptor.textureType = MTLTextureType2D
        descriptor.pixelFormat = MTLPixelFormatBGRA8Unorm
        descriptor.mipmapLevelCount = 1UL

        val mtlTexture = device.newTextureWithDescriptor(descriptor) ?: throw IllegalStateException("Can't create MTLTexture")
        val texture = makeMetalTexture(width, height, mtlTexture.objcPtr())
        return try {
            val surface = gpuContext.makeSurface(texture) ?: throw IllegalStateException("Can't create Surface")
            surface.use { action(it) }
        } finally {
            texture.close()
        }
    }

    override fun flushAndSubmit(surface: Surface) {
        gpuContext.submit()
    }

    override suspend fun awaitGPUCompletion() {
        val commandBuffer = commandQueue.commandBuffer() ?: return
        suspendCoroutine { continuation ->
            commandBuffer.addCompletedHandler {
                continuation.resume(Unit)
            }

            commandBuffer.commit()
        }
    }

}