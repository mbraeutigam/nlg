package app.nlg

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode

/** Expands tone and effects if collapsed (e.g. restored state); this makes their rows visible for the test. */
internal fun ComposeTestRule.openLookSections() {
    for ((section, row) in listOf("tone" to "simple_row_contrast", "effects" to "effect_recipe_row")) {
        waitForIdle()
        if (onAllNodes(hasTestTag(row)).fetchSemanticsNodes().isEmpty())
            onNodeWithTag("look_section_$section").performScrollTo().performClick()
    }
    waitForIdle()
}

/** Switches the effect [id] on (or off) in the sheet "Effekt hinzufügen" (add effect) and closes the sheet again. */
internal fun ComposeTestRule.toggleEffect(id: String) {
    openLookSections()
    onNodeWithTag("effect_add").performScrollTo().performClick()
    waitUntil(5_000) { onAllNodes(hasTestTag("effect_list")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag("effect_list").performScrollToNode(hasTestTag("add_$id"))
    onNodeWithTag("add_$id").performClick()
    waitForIdle()
    androidx.test.espresso.Espresso.pressBack()
    waitUntil(5_000) { onAllNodes(hasTestTag("effect_list")).fetchSemanticsNodes().isEmpty() }
}

/** Scrolls the film row to the tile [id] and taps it. */
internal fun ComposeTestRule.pickFilmTile(id: String) {
    onNodeWithTag("simple_row_film").performScrollTo()
    val filmTile = SemanticsMatcher("Film tile") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("simple_film_") == true
    }
    onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
        hasScrollToIndexAction() and hasAnyDescendant(filmTile), useUnmergedTree = true)
        .performScrollToNode(hasTestTag("simple_film_$id"))
    onNodeWithTag("simple_film_$id").performScrollTo().performClick()
}
