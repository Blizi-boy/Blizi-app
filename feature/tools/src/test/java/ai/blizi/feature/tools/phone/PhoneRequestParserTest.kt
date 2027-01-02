package ai.blizi.feature.tools.phone

import ai.blizi.feature.tools.ToolArgumentException
import ai.blizi.feature.tools.control.ElementSelector
import ai.blizi.feature.tools.control.PhoneActionTap
import ai.blizi.feature.tools.control.PhoneActionType
import ai.blizi.feature.tools.control.PhoneRequest
import ai.blizi.feature.tools.control.Target
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRequestParserTest {

    private fun parse(json: String): PhoneRequest =
        PhoneRequestParser.parse(Json.parseToJsonElement(json) as JsonObject)

    @Test
    fun `type uses text as content and not as a selector`() {
        val action = parse("""{"action":"type","text":"mom"}""").steps.single().action as PhoneActionType

        assertEquals("mom", action.text)
        assertNull(action.target)
    }

    @Test
    fun `type accepts an element number, submit flag and alias keys`() {
        val byElement = parse(
            """{"action":"type","element":12,"text":"hi","submit":true}""",
        ).steps.single().action as PhoneActionType
        assertEquals(Target.Numbered(12), byElement.target)
        assertEquals("hi", byElement.text)
        assertTrue(byElement.submit)

        val aliased = parse("""{"action":"type","value":"hello"}""").steps.single().action as PhoneActionType
        assertEquals("hello", aliased.text)
        assertNull(aliased.target)
    }

    @Test
    fun `type without text returns a recoverable example`() {
        val error = assertThrows(ToolArgumentException::class.java) {
            parse("""{"action":"type","element":4}""")
        }

        assertTrue(error.message.orEmpty().contains("\"text\""))
        assertTrue(error.message.orEmpty().contains("e.g."))
    }

    @Test
    fun `tap still treats text as a selector`() {
        val action = parse("""{"action":"tap","text":"Search"}""").steps.single().action as PhoneActionTap

        assertEquals(Target.Selected(ElementSelector(text = "Search", id = null, role = null)), action.target)
    }
}
