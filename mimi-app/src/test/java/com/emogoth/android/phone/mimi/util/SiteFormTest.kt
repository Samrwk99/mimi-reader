package com.emogoth.android.phone.mimi.util

import com.emogoth.android.phone.mimi.site.engine.Draft
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SiteFormTest {
    private val source = File("src/main/assets/site_form.js").readText()

    @Test
    fun theTextGoesInAsDataOnly() {
        val text = ">>1\n\"quoted\" </script> $1 MIMI \u2028 ü"
        val draft = Draft("b", 10, "Me", "sage", "", text, "secret", listOf(File("/x/a b.png")), true)
        val script = SiteForm(draft, "s.test").script("fill(MIMI_DRAFT);")
        assertFalse(script.contains("</script>"))
        assertFalse(script.contains("\u2028"))
        val data = JsonParser.parseString(script.removePrefix("fill(").removeSuffix(");")).asJsonObject
        assertEquals(text, data["comment"].asString)
        assertEquals(10, data["thread"].asInt)
        val file = data["files"].asJsonArray.single().asJsonObject
        assertEquals("a b.png", file["name"].asString)
        assertEquals("image/png", file["type"].asString)
        // The address can't be guessed, and changes every time.
        assertTrue(Regex("/mimi-[0-9a-f-]{36}/0").matches(file["address"].asString))
        assertFalse(SiteForm(draft, "s.test").script("MIMI_DRAFT") == SiteForm(draft, "s.test").script("MIMI_DRAFT"))
        assertEquals(1, source.split("MIMI_DRAFT").size - 1)
    }

    @Test
    fun onlyARealPostCounts() {
        assertEquals(77L, SiteForm.read("\"10/77\"")!!.post)
        assertEquals(10L, SiteForm.read("\"10/77\"")!!.thread)
        for (answer in listOf(null, "null", "\"\"", "\"10/0\"", "\"10/\"", "\"a/b\"", "\"1/2/3\"")) assertNull(answer, SiteForm.read(answer))
    }

    @Test
    fun readsWhatThePageSays() {
        val state = SiteForm.state("\"{\\\"ready\\\":\\\"send\\\",\\\"filled\\\":true,\\\"tried\\\":false,\\\"refused\\\":\\\"Too \\\\\\\"fast\\\\\\\"\\\"}\"")
        assertEquals("send", state.ready)
        assertTrue(state.filled)
        assertEquals(false, state.tried)
        assertEquals("Too \"fast\"", state.refused)
        assertNull(state.posted)
        assertEquals(77L, SiteForm.state("\"{\\\"posted\\\":\\\"10/77\\\",\\\"tried\\\":true}\"").posted!!.post)
        for (answer in listOf(null, "null", "\"\"", "\"{\"", "\"{}\"", "7")) {
            assertNull(answer, SiteForm.state(answer).ready)
            assertNull(answer, SiteForm.state(answer).tried)
        }
    }
}
