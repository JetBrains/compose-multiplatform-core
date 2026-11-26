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

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.uikit.utils.CMPViewReservedRegion
import androidx.compose.ui.uikit.utils.CMPHingeStatus
import androidx.compose.ui.uikit.utils.CMPHingeStatusFullyOpen
import androidx.compose.ui.uikit.utils.CMPHingeStatusPartiallyOpen
import androidx.compose.ui.uikit.utils.CMPWindowPostureUtils
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionKind
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionKindDivision
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionKindOcclusion
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionQueryOptions
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionQueryOptionsIncludeInactive
import androidx.compose.ui.uikit.utils.CMPWindowReservedRegionQueryOptionsNone
import androidx.compose.ui.unit.Density
import kotlin.math.max
import kotlinx.cinterop.useContents
import platform.UIKit.UIView

internal data class UIKitWindowHingeSnapshot(
    val status: CMPHingeStatus,
    val angle: Double,
)

internal data class UIKitWindowPostureSnapshot(
    val hinge: UIKitWindowHingeSnapshot? = null,
    val divisionRegions: List<CMPViewReservedRegion> = emptyList(),
    val occlusionRegions: List<CMPViewReservedRegion> = emptyList(),
)

internal fun UIKitWindowHingeSnapshot?.toUIKitWindowPostureSnapshot(
    view: UIView,
): UIKitWindowPostureSnapshot {
    val hinge = this ?: return UIKitWindowPostureSnapshot()
    return UIKitWindowPostureSnapshot(
        hinge = hinge,
        divisionRegions = reservedRegions(
            view = view,
            kind = CMPWindowReservedRegionKindDivision,
            options = CMPWindowReservedRegionQueryOptionsIncludeInactive,
        ),
        occlusionRegions = reservedRegions(
            view = view,
            kind = CMPWindowReservedRegionKindOcclusion,
            options = CMPWindowReservedRegionQueryOptionsNone,
        ),
    )
}

private fun reservedRegions(
    view: UIView,
    kind: CMPWindowReservedRegionKind,
    options: CMPWindowReservedRegionQueryOptions,
): List<CMPViewReservedRegion> {
    val regions = CMPWindowPostureUtils.reservedRegionsInView(
        view = view,
        kind = kind,
        options = options,
    )
    return regions.filterIsInstance<CMPViewReservedRegion>()
}

internal fun UIKitWindowPostureSnapshot.toPlatformWindowPosture(
    density: Density,
): PlatformWindowPosture {
    val hinge = hinge ?: return PlatformWindowPosture()
    val status = hinge.status
    if (status != CMPHingeStatusPartiallyOpen && status != CMPHingeStatusFullyOpen) {
        return PlatformWindowPosture()
    }

    val isFlat = status == CMPHingeStatusFullyOpen
    val isSeparating = status == CMPHingeStatusPartiallyOpen
    val scale = density.density
    val occlusionRects = occlusionRegions.map { it.hingeRect() }

    val hinges = divisionRegions.map { region ->
        val hingeRect = region.hingeRect()
        PlatformWindowHinge(
            bounds = Rect(
                left = (hingeRect.left * scale).toFloat(),
                top = (hingeRect.top * scale).toFloat(),
                right = (hingeRect.right * scale).toFloat(),
                bottom = (hingeRect.bottom * scale).toFloat(),
            ),
            isFlat = isFlat,
            isVertical = hingeRect.width <= hingeRect.height,
            isSeparating = isSeparating,
            isOccluding = occlusionRects.any { it.intersects(hingeRect) },
        )
    }

    return PlatformWindowPosture(
        isTabletop = hinges.any { !it.isVertical && !it.isFlat },
        hingeList = hinges,
    )
}

private data class HingeRect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top

    fun intersects(other: HingeRect): Boolean =
        left <= other.right && right >= other.left &&
            top <= other.bottom && bottom >= other.top
}

private fun CMPViewReservedRegion.hingeRect(): HingeRect {
    val frame = this.frame
    val margins = this.margins
    return frame.useContents {
        val leftMargin = margins.useContents { left }
        val topMargin = margins.useContents { top }
        val rightMargin = margins.useContents { right }
        val bottomMargin = margins.useContents { bottom }

        val left = origin.x + leftMargin
        val top = origin.y + topMargin
        val right = max(left, origin.x + size.width - rightMargin)
        val bottom = max(top, origin.y + size.height - bottomMargin)
        HingeRect(left, top, right, bottom)
    }
}
