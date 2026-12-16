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

package androidx.compose.ui.platform.accessibility

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.VerbatimTtsAnnotation
import androidx.compose.ui.util.fastForEach
import kotlin.math.roundToInt
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.OSVersion
import org.jetbrains.skiko.available
import platform.Foundation.NSAttributedString
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableAttributedString
import platform.Foundation.NSNumber
import platform.Foundation.NSRange
import platform.Foundation.addAttribute
import platform.Foundation.create
import platform.UIKit.UIAccessibilityCustomAction
import platform.UIKit.UIAccessibilitySpeechAttributeLanguage
import platform.UIKit.UIAccessibilitySpeechAttributeSpellOut
import platform.UIKit.UIAccessibilityTraitAdjustable
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIAccessibilityTraitHeader
import platform.UIKit.UIAccessibilityTraitImage
import platform.UIKit.UIAccessibilityTraitNone
import platform.UIKit.UIAccessibilityTraitNotEnabled
import platform.UIKit.UIAccessibilityTraitSelected
import platform.UIKit.UIAccessibilityTraitStaticText
import platform.UIKit.UIAccessibilityTraitToggleButton
import platform.UIKit.UIAccessibilityTraitUpdatesFrequently
import platform.UIKit.UIAccessibilityTraits

// Private accessibility trait for text fields
internal val CMPAccessibilityTraitTextView: UIAccessibilityTraits = (1UL shl 18) or (1UL shl 47)
internal val CMPAccessibilityTraitIsEditing: UIAccessibilityTraits = 1UL shl 21
internal val CMPAccessibilityTraitToggle: UIAccessibilityTraits = 1UL shl 53
internal val CMPAccessibilityTraitSecureTextField: UIAccessibilityTraits = 1UL shl 24
internal val CMPAccessibilityTraitTabButton: UIAccessibilityTraits = 1UL shl 28

// The character used by the native secure UITextField to obfuscate its accessibility value
private const val SecureTextObfuscationChar = '\u2022'

// Private attributed string key used by the native secure UITextField in its accessibility value.
// It makes VoiceOver announce the number of characters instead of reading the obfuscation chars.
private const val CMPAccessibilityTokenSecure = "UIAccessibilityTokenSecure"

private val SemanticsConfiguration.isObfuscatedPassword: Boolean
    get() = contains(SemanticsProperties.Password) &&
        getOrNull(SemanticsProperties.IsPasswordObfuscated) != false

internal fun SemanticsConfiguration.accessibilityTraits(): UIAccessibilityTraits {
    var result = UIAccessibilityTraitNone

    if (contains(SemanticsProperties.LiveRegion)) {
        // TODO: LiveRegionMode in the config is currently ignored.
        //  the default behavior due this flag set will actually do `Polite` announcements
        //  to do `Assertive` announcements, we need to post a notification explicitly on each change
        //  which we need to track manually
        result = result or UIAccessibilityTraitUpdatesFrequently
    }

    if (contains(SemanticsProperties.Disabled)) {
        result = result or UIAccessibilityTraitNotEnabled
    }

    getOrNull(SemanticsProperties.Selected)?.let { selected ->
        if (selected) {
            result = result or UIAccessibilityTraitSelected
        }
    }

    if (contains(SemanticsProperties.Heading)) {
        result = result or UIAccessibilityTraitHeader
    }

    if (contains(SemanticsProperties.ToggleableState)) {
        result = result or CMPAccessibilityTraitToggle
    }

    if (contains(SemanticsProperties.ProgressBarRangeInfo)) {
        if (contains(SemanticsActions.SetProgress)) {
            result = result or UIAccessibilityTraitAdjustable
        }
    }

    if (contains(SemanticsProperties.EditableText)) {
        result = result or CMPAccessibilityTraitTextView
        if (isObfuscatedPassword) {
            result = result or CMPAccessibilityTraitSecureTextField
        }
        if (getOrNull(SemanticsProperties.Focused) == true) {
            result = result or CMPAccessibilityTraitIsEditing
        }
    } else if (contains(SemanticsActions.OnClick)) {
        result = result or UIAccessibilityTraitButton
    }

    getOrNull(SemanticsProperties.Role)?.let { role ->
        when (role) {
            Role.Button -> {
                result = result or UIAccessibilityTraitButton
            }

            Role.DropdownList -> {
                result = result or UIAccessibilityTraitAdjustable
            }

            Role.Image -> {
                result = result or UIAccessibilityTraitImage
            }

            Role.Switch -> {
                if (available(OS.Ios to OSVersion(major = 17))) {
                    result = result or UIAccessibilityTraitToggleButton
                }
            }

            Role.Tab -> {
                result = result or UIAccessibilityTraitButton or CMPAccessibilityTraitTabButton
            }
        }
    }

    if (result == UIAccessibilityTraitNone &&
        contains(SemanticsProperties.Text) &&
        contains(SemanticsActions.GetTextLayoutResult) &&
        contains(SemanticsActions.ShowTextSubstitution)
    ) {
        result = result or UIAccessibilityTraitStaticText
    }

    return result
}

/**
 * The hint VoiceOver reads after the label, the value and the traits of the focused element.
 *
 * It carries the [SemanticsProperties.Error] description, so that an error of the element, such
 * as a validation error of a text field, is announced when the element receives accessibility
 * focus, without replacing its label or its value. The [SemanticsActions.OnClick] label follows.
 */
internal fun SemanticsConfiguration.accessibilityHint(): String? {
    val error = getOrNull(SemanticsProperties.Error)?.takeIf { it.isNotBlank() }
    val onClickLabel = getOrNull(SemanticsActions.OnClick)?.label
    return when {
        error == null -> onClickLabel
        onClickLabel.isNullOrBlank() -> error
        else -> "$error, $onClickLabel"
    }
}

internal fun SemanticsConfiguration.accessibilityAttributedValue(): NSAttributedString? {
    getOrNull(SemanticsProperties.StateDescription)?.takeIf { it.isNotBlank() }?.let {
        return it.toAccessibilityNSAttributedString()
    }

    if (contains(SemanticsProperties.EditableText)) {
        getOrNull(SemanticsProperties.EditableText)
            ?.takeIf { it.isNotBlank() }
            ?.let {
                return if (isObfuscatedPassword) {
                    it.text.toSecureAccessibilityNSAttributedString()
                } else {
                    it.toAccessibilityNSAttributedString()
                }
            }

        getOrNull(SemanticsProperties.Text)
            ?.joinToString("\n")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it.toAccessibilityNSAttributedString() }
    }

    getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let {
        return if (it.range.endInclusive > it.range.start) {
            val fraction = (it.current - it.range.start) /
                (it.range.endInclusive - it.range.start)
            "${(fraction * 100f).roundToInt()}%".toAccessibilityNSAttributedString()
        } else {
            null
        }
    }

    getOrNull(SemanticsProperties.ToggleableState)?.let { state ->
        return when (state) {
            ToggleableState.On -> "1"
            ToggleableState.Off -> "0"
            ToggleableState.Indeterminate -> null
        }?.toAccessibilityNSAttributedString()
    }

    return null
}

/**
 * Creates an accessibility value matching the native secure UITextField: every code point is
 * replaced with [SecureTextObfuscationChar] and the string is marked with
 * [CMPAccessibilityTokenSecure].
 */
@OptIn(BetaInteropApi::class)
private fun String.toSecureAccessibilityNSAttributedString(): NSAttributedString {
    val obfuscated = obfuscated()
    val result = NSMutableAttributedString.create(string = obfuscated)
    result.addAttribute(
        CMPAccessibilityTokenSecure,
        NSNumber(bool = true),
        nsRange(0, obfuscated.length)
    )
    return result
}

/**
 * Replaces every code point with [SecureTextObfuscationChar].
 */
private fun String.obfuscated(): String {
    var codePointCount = 0
    var index = 0
    while (index < length) {
        val isSurrogatePair = this[index].isHighSurrogate() &&
            getOrNull(index + 1)?.isLowSurrogate() == true
        index += if (isSurrogatePair) 2 else 1
        codePointCount++
    }
    return SecureTextObfuscationChar.toString().repeat(codePointCount)
}

@OptIn(BetaInteropApi::class)
internal fun AnnotatedString.toAccessibilityNSAttributedString(): NSAttributedString {
    val result = NSMutableAttributedString.create(string = text)

    spanStyles.fastForEach { range ->
        if (range.end > range.start) {
            range.item.localeList?.forEach { locale ->
                result.addAttribute(
                    UIAccessibilitySpeechAttributeLanguage,
                    locale.toLanguageTag(),
                    nsRange(range.start, range.end)
                )
            }
        }
    }

    getTtsAnnotations(0, text.length).fastForEach { range ->
        if (range.end > range.start && range.item is VerbatimTtsAnnotation) {
            result.addAttribute(
                UIAccessibilitySpeechAttributeSpellOut,
                NSNumber(bool = true),
                nsRange(range.start, range.end)
            )
        }
    }

    return result
}

private fun nsRange(start: Int, end: Int): CValue<NSRange> =
    NSMakeRange(loc = start.toULong(), len = (end - start).toULong())

@OptIn(BetaInteropApi::class)
internal fun String.toAccessibilityNSAttributedString(): NSAttributedString =
    NSAttributedString.create(string = this)

internal fun SemanticsConfiguration.accessibilityCustomActions():
    List<UIAccessibilityCustomAction> {
    return getOrNull(SemanticsActions.CustomActions)?.let { actions ->
        actions.map {
            UIAccessibilityCustomAction(
                name = it.label,
                actionHandler = { _ ->
                    if (contains(SemanticsProperties.Disabled)) {
                        false
                    } else {
                        it.action.invoke()
                    }
                }
            )
        }
    } ?: emptyList()
}