/*
 * Copyright 2020 The Android Open Source Project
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

package androidx.compose.ui.input.key

import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import java.awt.event.KeyEvent
import javax.swing.JPanel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class KeyTest {
    @Suppress("DEPRECATION")
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun desktopKey_to_composeKey() {
        // Arrange.
        val desktopKeyCode = KeyEvent.VK_ALT
        val desktopKeyLocation = KeyEvent.KEY_LOCATION_LEFT

        // Act.
        val desktopKey = Key(desktopKeyCode, desktopKeyLocation)

        // Assert.
        assertThat(desktopKey).isEqualTo(Key.AltLeft)
    }

    @Test
    fun composeKey_to_desktopKeyCode() {
        // Arrange.
        val key = Key.A

        // Act.
        val nativeKeyCode = key.nativeKeyCode

        // Arrange.
        assertThat(nativeKeyCode).isEqualTo(KeyEvent.VK_A)
    }

    @Test
    fun composeKey_to_standardDesktopKeyLocation() {
        // Arrange.
        val key = Key.A

        // Act.
        val desktopKeyLocation = key.nativeKeyLocation

        // Arrange.
        assertThat(desktopKeyLocation).isEqualTo(KeyEvent.KEY_LOCATION_STANDARD)
    }

    @Test
    fun composeKey_to_knownDesktopKeyLocation() {
        // Arrange.
        val key = Key.AltLeft

        // Act.
        val desktopKeyLocation = key.nativeKeyLocation

        // Arrange.
        assertThat(desktopKeyLocation).isEqualTo(KeyEvent.KEY_LOCATION_LEFT)
    }

    @Test
    fun awtNumPadArrows_to_composeKey() {
        // With Num Lock off, AWT sends VK_KP_* on Linux and regular arrow codes on Windows
        val expectedKeys = mapOf(
            KeyEvent.VK_KP_UP to Key.NumPadDirectionUp,
            KeyEvent.VK_KP_DOWN to Key.NumPadDirectionDown,
            KeyEvent.VK_KP_LEFT to Key.NumPadDirectionLeft,
            KeyEvent.VK_KP_RIGHT to Key.NumPadDirectionRight,
            KeyEvent.VK_UP to Key.NumPadDirectionUp,
            KeyEvent.VK_DOWN to Key.NumPadDirectionDown,
            KeyEvent.VK_LEFT to Key.NumPadDirectionLeft,
            KeyEvent.VK_RIGHT to Key.NumPadDirectionRight,
        )

        for ((awtKeyCode, expectedKey) in expectedKeys) {
            for (id in listOf(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED)) {
                val awtEvent = awtKeyEvent(id, awtKeyCode, KeyEvent.KEY_LOCATION_NUMPAD)
                val composeEvent = awtEvent.toComposeEvent()

                assertThat(composeEvent.key).isEqualTo(expectedKey)
                // The original event must stay available with its original key code
                assertThat(composeEvent.awtEventOrNull).isSameInstanceAs(awtEvent)
                assertThat(awtEvent.keyCode).isEqualTo(awtKeyCode)
            }
        }
    }

    @Test
    fun awtStandardArrow_to_composeKey() {
        val awtEvent =
            awtKeyEvent(KeyEvent.KEY_PRESSED, KeyEvent.VK_LEFT, KeyEvent.KEY_LOCATION_STANDARD)

        assertThat(awtEvent.toComposeEvent().key).isEqualTo(Key.DirectionLeft)
    }

    @Test
    fun numPadArrowNativeKeyCode_roundTrip() {
        val key = Key(KeyEvent.VK_KP_LEFT, KeyEvent.KEY_LOCATION_NUMPAD)

        assertThat(key.nativeKeyCode).isEqualTo(KeyEvent.VK_KP_LEFT)
        assertThat(key.nativeKeyLocation).isEqualTo(KeyEvent.KEY_LOCATION_NUMPAD)
    }

    private fun awtKeyEvent(id: Int, keyCode: Int, keyLocation: Int) =
        KeyEvent(JPanel(), id, 0, 0, keyCode, KeyEvent.CHAR_UNDEFINED, keyLocation)
}
