/*
 * Copyright 2024 The Android Open Source Project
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

package androidx.compose.foundation

import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.uikit.utils.CMPTextLoupeSession
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.getAndUpdate
import kotlinx.atomicfu.updateAndGet
import kotlinx.cinterop.CValue
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSize
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIColor
import platform.UIKit.UIView

@Stable
internal interface PlatformMagnifierFactory {

    fun create(
        view: UIView,
        color: Color
    ): PlatformMagnifier

    companion object {
        @Stable
        fun getForCurrentPlatform(): PlatformMagnifierFactory =
            when {
                !isPlatformMagnifierSupported() -> {
                    throw UnsupportedOperationException(
                        "Magnifier is only supported on iOS 17 and higher."
                    )
                }
                else -> PlatformMagnifierFactoryIos17Impl
            }
    }
}

internal interface PlatformMagnifier {

    /** Returns the actual size of the magnifier widget, even if not specified at creation. */
    val size: CValue<CGSize>

    /** Causes the magnifier to re-copy the magnified pixels.*/
    fun updateContent()

    /**
     * Sets the properties on a Magnifier instance that can be updated without recreating the
     * magnifier.
     */
    fun update(sourceCenter: CValue<CGPoint>)

    fun dismiss()
}

@Stable
internal object PlatformMagnifierFactoryIos17Impl : PlatformMagnifierFactory {

    override fun create(
        view: UIView,
        color: Color
    ): PlatformMagnifier {

        val tint = color.takeIf { it.isSpecified }?.let {
            UIColor(
                red = it.red.toDouble(),
                green = it.green.toDouble(),
                blue = it.blue.toDouble(),
                alpha = it.alpha.toDouble(),
            )
        }

        return PlatformMagnifierImpl(
            loupeSessionFactory = {
                val lastTint = view.tintColor

                if (tint != null) {
                    // magnifier border color depends on view tint
                    view.tintColor = tint
                }

                checkNotNull(
                    CMPTextLoupeSession.beginLoupeSessionAtPoint(
                        point = it,
                        fromSelectionWidgetView = null,
                        inView = view
                    )
                ).also {
                    // restore tint to previous value
                    // magnifer won't change its color until the next beginLoupeSessionAtPoint call
                   view.tintColor = lastTint
                }
            }
        )
    }

    class PlatformMagnifierImpl(
        val loupeSessionFactory: (CValue<CGPoint>) -> CMPTextLoupeSession
    ) : PlatformMagnifier {

        override val size: CValue<CGSize> = CGSizeMake(115.0, 80.0)

        private val loupeSession = atomic<CMPTextLoupeSession?>(null)

        override fun updateContent() {
            // is not required. loupe redraws automatically
        }

        override fun update(sourceCenter: CValue<CGPoint>) {
            val session = loupeSession.value
                ?: loupeSession.updateAndGet { it ?: loupeSessionFactory(sourceCenter) }

            session?.moveToPoint(
                point = sourceCenter,
                withCaretRect = CGRectZero.readValue(),
                trackingCaret = false
            )
        }

        override fun dismiss() {
            loupeSession.getAndUpdate { null }?.invalidate()
        }
    }
}
