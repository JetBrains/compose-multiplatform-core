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

import XCTest
import Metal
import QuartzCore

final class CMPMetalDrawablesHandlerTests: XCTestCase {
    private var layer: CAMetalLayer!
    private var handler: CMPMetalDrawablesHandler!

    override func setUpWithError() throws {
        try super.setUpWithError()
        let device = try XCTUnwrap(MTLCreateSystemDefaultDevice(), "Metal device required")
        layer = CAMetalLayer()
        layer.device = device
        layer.pixelFormat = .bgra8Unorm
        layer.framebufferOnly = false
        layer.allowsNextDrawableTimeout = true
        handler = CMPMetalDrawablesHandler(metalLayer: layer)
    }

    override func tearDownWithError() throws {
        handler = nil
        layer = nil
        try super.tearDownWithError()
    }

    func testDrawableTextureDimensionsMatchDrawableSizeAcrossResizes() throws {
        let sizes: [(CGFloat, CGFloat, CGFloat)] = [
            (100, 150, 1.0),
            (390, 844, 3.0),
            (301, 503, 2.0),
            (1206, 2622, 1.0),
        ]

        for (width, height, scale) in sizes {
            layer.contentsScale = scale
            layer.drawableSize = CGSize(width: width, height: height)

            let drawable = try XCTUnwrap(handler.nextDrawable())

            XCTAssertEqual(handler.drawableTextureWidth(drawable), UInt(width))
            XCTAssertEqual(handler.drawableTextureHeight(drawable), UInt(height))
            handler.releaseDrawable(drawable)
        }
    }

    func testRepeatedAcquireAndReleaseDoesNotExhaustDrawablePool() throws {
        layer.drawableSize = CGSize(width: 200, height: 300)

        for _ in 0..<20 {
            let drawable = try XCTUnwrap(handler.nextDrawable())

            XCTAssertEqual(handler.drawableTextureWidth(drawable), 200)
            XCTAssertEqual(handler.drawableTextureHeight(drawable), 300)
            handler.releaseDrawable(drawable)
        }
    }
}
