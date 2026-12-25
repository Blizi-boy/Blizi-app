package ai.blizi.feature.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FishKeyShapeTest {

    private val fishKey = "sk-fish-AbCdEf0123456789AbCdEf012345"
    private val nvidiaKey = "nvapi-AbCdEf0123456789AbCdEf0123456789AbCdEf0123"

    @Test
    fun `prefix categories recognise documented key families`() {
        assertEquals(FishKeyShape.PREFIX_FISH, FishKeyShape.prefixCategory(fishKey))
        assertEquals(FishKeyShape.PREFIX_FISH, FishKeyShape.prefixCategory("  $fishKey  "))
        assertEquals(FishKeyShape.PREFIX_EPHEMERAL_FISH, FishKeyShape.prefixCategory("ek-fish-token-123456789"))
        assertEquals(FishKeyShape.PREFIX_NVIDIA, FishKeyShape.prefixCategory(nvidiaKey))
        assertEquals(FishKeyShape.PREFIX_BEARER, FishKeyShape.prefixCategory("Bearer $fishKey"))
        assertEquals(FishKeyShape.PREFIX_JWT, FishKeyShape.prefixCategory("eyJhbGciOiJIUzI1NiJ9.abc.def"))
        assertEquals(FishKeyShape.PREFIX_SK_OTHER, FishKeyShape.prefixCategory("sk-proj-abc123"))
        assertEquals(FishKeyShape.PREFIX_HEX32, FishKeyShape.prefixCategory("0123456789abcdef0123456789abcdef"))
        assertEquals(
            FishKeyShape.PREFIX_UUID,
            FishKeyShape.prefixCategory("93356312-9e56-4b19-a115-bedd57b7406a"),
        )
        assertEquals(FishKeyShape.PREFIX_OTHER, FishKeyShape.prefixCategory("hello"))
    }

    @Test
    fun `describe never contains characters from the key itself`() {
        val description = FishKeyShape.describe("  \"$nvidiaKey\"  ")

        assertEquals(
            "prefix=other, length=${nvidiaKey.length + 2}, outerWhitespace=true, innerWhitespace=false, " +
                "nonAsciiOrControl=false, quotes=true",
            description,
        )
        assertFalse(description.contains("AbCdEf"))
        assertFalse(description.contains("nvapi-Ab"))
    }

    @Test
    fun `describe flags inner whitespace and non-ascii characters`() {
        val description = FishKeyShape.describe("sk-fish-abc def\u00e9")

        assertTrue(description.startsWith("prefix=sk-fish-, "))
        assertTrue(description.contains("innerWhitespace=true"))
        assertTrue(description.contains("nonAsciiOrControl=true"))
        assertFalse(description.contains("abc"))
    }

    @Test
    fun `a full sk-fish key has no problem`() {
        assertNull(FishKeyShape.problem(fishKey))
        assertNull(FishKeyShape.problem("  $fishKey  "))
        assertNull(FishKeyShape.problem("sk-fish-123456789"))
    }

    @Test
    fun `an nvidia key is named plainly as the wrong key`() {
        val problem = FishKeyShape.problem(nvidiaKey)

        assertNotNull(problem)
        assertTrue(problem!!.contains("NVIDIA API key"))
        assertTrue(problem.contains("not a Fish Audio key"))
        assertTrue(problem.contains("sk-fish-"))
        assertFalse(problem.contains(nvidiaKey))
        assertFalse(problem.contains("AbCdEf"))
    }

    @Test
    fun `ephemeral token, bearer prefix and other values are rejected with plain advice`() {
        val ephemeral = FishKeyShape.problem("ek-fish-one-time-token-123456")
        assertNotNull(ephemeral)
        assertTrue(ephemeral!!.contains("sk-fish-"))

        val bearer = FishKeyShape.problem("Bearer sk-fish-1234567890")
        assertNotNull(bearer)
        assertTrue(bearer!!.contains("Bearer"))
        assertTrue(bearer.contains("sk-fish-"))

        val other = FishKeyShape.problem("not-a-fish-key")
        assertNotNull(other)
        assertTrue(other!!.contains("sk-fish-"))
    }

    @Test
    fun `too-short sk-fish value is called incomplete`() {
        val problem = FishKeyShape.problem("sk-fish-123")

        assertNotNull(problem)
        assertTrue(problem!!.contains("incomplete"))
    }
}
