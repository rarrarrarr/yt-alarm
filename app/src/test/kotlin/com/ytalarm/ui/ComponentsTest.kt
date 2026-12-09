package com.ytalarm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The shared Compose pieces (Components.kt), run in Robolectric. */
@RunWith(RobolectricTestRunner::class)
class ComponentsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchRowFlipsFromAnywhereOnTheRowAndReadsAsOneSwitch() {
        compose.setContent {
            YtAlarmTheme {
                var on by remember { mutableStateOf(false) }
                SwitchRow("Walk to stop", "Off", on, { on = it })
            }
        }
        // The label's node is the row itself: merged, with the switch's role and state.
        val row = compose.onNodeWithText("Walk to stop", useUnmergedTree = false)
        row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        row.assertIsOff()
        compose.onNodeWithText("Off").performClick()
        row.assertIsOn()
    }

    @Test fun valueRowShowsItsValueAndClicks() {
        var clicks = 0
        compose.setContent { YtAlarmTheme { ValueRow("Snooze length", "8 min", { clicks++ }) } }
        compose.onNodeWithText("8 min").performClick()
        assertEquals(1, clicks)
    }

    @Test fun numberDialogOkGivesTheNumberAndCancelDoesNot() {
        var set: Int? = null
        var open by mutableStateOf(true)
        compose.setContent {
            YtAlarmTheme {
                if (open) NumberDialog("Snooze length", "min", 1, 60, 8, { set = it }, { open = false })
            }
        }
        compose.onNodeWithText("Cancel").performClick()
        assertNull(set)

        open = true
        compose.onNodeWithText("OK").performClick()
        assertEquals(8, set)
        compose.onNodeWithText("Snooze length").assertDoesNotExist()
    }

    @Test fun numberDialogKeepsTheCurrentValueInRange() {
        var set: Int? = null
        compose.setContent { YtAlarmTheme { NumberDialog("Steps to walk", "steps", 1, 50, 99, { set = it }, {}) } }
        compose.onNodeWithText("OK").performClick()
        assertEquals(50, set)
    }
}
