package no.turlink.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SharedCasesTest {
    private fun read(text: String) = resolveSharedCases(JSONObject(text), "made-up.json")

    @Test
    fun `a name stands for its value, however deep, and named is not among the groups`() {
        val cases = read("""{"named":{"a":{"one":["@b.two"]},"b":{"two":2}},"group":[{"value":"@a.one","text":"a@b"}]}""")

        val one = cases.getJSONArray("group").getJSONObject(0)
        assertEquals(2, one.getJSONArray("value").getInt(0))
        // Only a string that begins with `@` is a name.
        assertEquals("a@b", one.getString("text"))
        assertEquals(setOf("group"), cases.keys().asSequence().toSet())
    }

    @Test
    fun `a name that is not there fails`() {
        for (name in listOf("@a.none", "@none.one", "@a")) {
            assertThrows(name, IllegalStateException::class.java) {
                read("""{"named":{"a":{"one":1}},"group":["$name"]}""")
            }
        }
    }
}
