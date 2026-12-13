package app.nlg.core.media

import app.nlg.core.presets.EffectLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Label of the effect recipe in the recipe of a photo (docs/51 §2.2). */
class RecipeEffectsTest {
    private val plain = Recipe(film = "warm400", output = "neutral")

    @Test
    fun labelRoundTrip() {
        val r = plain.copy(effects = EffectLabel("newsprint", "Zeitungsdruck", listOf("core.contrast")))
        val back = Recipe.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(r, back)
        assertFalse(back.extra.containsKey(EffectLabel.KEY))
        assertFalse(plain.toJson().has(EffectLabel.KEY))
    }

    @Test
    fun unreadableLabelIsKept() {
        val r = Recipe.fromJson(plain.toJson().put(EffectLabel.KEY, JSONObject().put("stack", 2)))
        assertNull(r.effects)
        assertEquals(2, r.toJson().getJSONObject(EffectLabel.KEY).getInt("stack"))
    }
}
