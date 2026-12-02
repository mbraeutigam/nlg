package app.nlg

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/** Expands tone and effects if collapsed, since initially only film is open; this makes their rows visible for the test. */
internal fun ComposeTestRule.openLookSections() {
    for ((section, row) in listOf("tone" to "simple_row_contrast", "effects" to "simple_row_grain")) {
        waitForIdle()
        if (onAllNodes(hasTestTag(row)).fetchSemanticsNodes().isEmpty())
            onNodeWithTag("look_section_$section").performScrollTo().performClick()
    }
    waitForIdle()
}
