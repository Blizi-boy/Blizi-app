package ai.blizi.core.data.secrets

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Runs on a real device: exercises the Android Keystore-backed secret store. */
@RunWith(AndroidJUnit4::class)
class KeystoreSecretStoreInstrumentedTest {

    private lateinit var context: Context
    private lateinit var prefsName: String
    private lateinit var store: KeystoreSecretStore

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        prefsName = "blizi_secrets_test_${System.nanoTime()}"
        store = KeystoreSecretStore(context, prefsName)
    }

    @After
    fun tearDown() {
        store.clear()
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun storesAndReadsBackValues() {
        val secret = "nvapi-test-roundtrip-1234567890"
        assertTrue(store.put(SecretKeys.NVIDIA_API_KEY, secret))
        assertTrue(store.contains(SecretKeys.NVIDIA_API_KEY))
        assertEquals(secret, store.get(SecretKeys.NVIDIA_API_KEY))
    }

    @Test
    fun storesCiphertextOnlyAtRest() {
        val secret = "sk-fish-PLAINTEXT-MUST-NOT-APPEAR-987654"
        assertTrue(store.put(SecretKeys.FISH_AUDIO_API_KEY, secret))

        val rawStored = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getString(SecretKeys.FISH_AUDIO_API_KEY, null)
        assertNotNull(rawStored)
        assertFalse(rawStored!!.contains("PLAINTEXT"))
        assertFalse(rawStored.contains(secret))
        assertTrue(rawStored.length > 20)
        assertEquals(secret, store.get(SecretKeys.FISH_AUDIO_API_KEY))
    }

    @Test
    fun usesFreshIvForEveryWrite() {
        store.put("k", "same-value")
        val first = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getString("k", null)
        store.put("k", "same-value")
        val second = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getString("k", null)
        assertNotNull(first)
        assertNotNull(second)
        assertFalse(first == second)
        assertEquals("same-value", store.get("k"))
    }

    @Test
    fun overwritesAndRemovesValues() {
        store.put("k", "first-value")
        store.put("k", "second-value")
        assertEquals("second-value", store.get("k"))

        store.remove("k")
        assertFalse(store.contains("k"))
        assertNull(store.get("k"))
    }

    @Test
    fun handlesUnicodeAndLongValues() {
        val value = "Sir — “Blizi” ✓ " + "x".repeat(3000)
        assertTrue(store.put("k", value))
        assertEquals(value, store.get("k"))
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        store.put("k", "integrity-check-value")
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val stored = prefs.getString("k", null)!!
        val tampered = if (stored[5] == 'A') stored.replaceRange(5, 6, "B") else stored.replaceRange(5, 6, "A")
        prefs.edit().putString("k", tampered).commit()

        assertNull(store.get("k"))
        assertFalse(store.contains("k"))
    }

    @Test
    fun clearRemovesEverything() {
        store.put("a", "value-a")
        store.put("b", "value-b")
        store.clear()
        assertNull(store.get("a"))
        assertNull(store.get("b"))
    }
}
