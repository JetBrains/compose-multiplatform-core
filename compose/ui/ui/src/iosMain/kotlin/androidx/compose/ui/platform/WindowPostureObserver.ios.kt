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

import androidx.compose.ui.uikit.utils.CMPKeyValueObserver
import androidx.compose.ui.uikit.utils.CMPHingeStatus
import androidx.compose.ui.uikit.utils.CMPWindowPostureUtils
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import platform.Foundation.NSKeyValueObservingOptionNew
import platform.Foundation.addObserver
import platform.Foundation.removeObserver
import platform.UIKit.UIInteractionProtocol
import platform.UIKit.UIView
import platform.UIKit.UIWindowScene
import platform.UIKit.addInteraction
import platform.UIKit.removeInteraction

internal class WindowPostureObserver(
    private val view: UIView,
    private val getScene: () -> UIWindowScene?,
    private val onUpdate: (UIKitWindowHingeSnapshot?) -> Unit,
) : CMPKeyValueObserver() {
    private var interaction: UIInteractionProtocol? = null
    private var lastHinge: UIKitWindowHingeSnapshot? = null
    private var windowScene: UIWindowScene? = null
    private var isStarted = false
    private var isObservingViewBounds = false
    private var isObservingSceneGeometry = false

    fun start() {
        if (isStarted) return
        isStarted = true

        if (!CMPWindowPostureUtils.isHingeSupported()) {
            onUpdate(null)
            return
        }

        view.addObserver(this, "bounds", NSKeyValueObservingOptionNew, null)
        isObservingViewBounds = true

        windowScene = getScene()
        windowScene?.addObserver(this, "effectiveGeometry", NSKeyValueObservingOptionNew, null)
        isObservingSceneGeometry = windowScene != null

        val createdInteraction = CMPWindowPostureUtils.hingeInteractionWithUpdateHandler(
            updateHandler = { isHingeAvailable, status, angle ->
                handleUpdate(isHingeAvailable, status, angle)
            },
        )
        interaction = createdInteraction
        createdInteraction?.let(view::addInteraction)
    }

    fun stop() {
        if (!isStarted) return

        if (isObservingViewBounds) {
            view.removeObserver(this, "bounds")
            isObservingViewBounds = false
        }
        if (isObservingSceneGeometry) {
            windowScene?.removeObserver(this, "effectiveGeometry")
            isObservingSceneGeometry = false
        }
        windowScene = null

        interaction?.let(view::removeInteraction)
        interaction = null
        lastHinge = null
        isStarted = false
    }

    override fun observeValueForKeyPath(
        keyPath: String?,
        ofObject: Any?,
        change: Map<Any?, *>?,
        context: CPointer<out CPointed>?,
    ) {
        if (keyPath != "bounds" && keyPath != "effectiveGeometry") return
        onUpdate(lastHinge)
    }

    private fun handleUpdate(
        isHingeAvailable: Boolean,
        status: CMPHingeStatus,
        angle: Double,
    ) {
        lastHinge = if (isHingeAvailable) {
            UIKitWindowHingeSnapshot(
                status = status,
                angle = angle,
            )
        } else {
            null
        }
        onUpdate(lastHinge)
    }
}
