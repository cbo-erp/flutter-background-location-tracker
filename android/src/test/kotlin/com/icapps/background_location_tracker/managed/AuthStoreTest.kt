package com.icapps.background_location_tracker.managed

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthStoreTest {

    private lateinit var authStore: AuthStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        authStore = AuthStore(context)
        authStore.clear()
    }

    @Test
    fun sanitizesTrailingSlashAndNormalizesEndpointPath() {
        val changed = authStore.syncCredentials(
            accessToken = " token-1 ",
            baseUrl = "https://api.example.com/// ",
            endpointPath = "v1/locations",
            empId = "EMP-1",
            headers = mapOf("X-App" to "Savera", "Content-Type" to "text/plain")
        )
        assertTrue(changed)

        val creds = authStore.getCredentials()
        assertNotNull(creds)
        assertEquals("https://api.example.com", creds!!.baseUrl)
        assertEquals("/v1/locations", creds.endpointPath)
        assertEquals("https://api.example.com/v1/locations", creds.fullUrl())
        assertEquals("token-1", creds.accessToken)
        assertEquals("EMP-1", creds.empId)
        assertEquals(mapOf("X-App" to "Savera"), creds.headers)
    }

    @Test
    fun allowsLocalhostHttpAndRejectsCleartextRemoteHttp() {
        assertTrue(
            authStore.syncCredentials(
                accessToken = "",
                baseUrl = "http://127.0.0.1:8080/",
                endpointPath = ""
            )
        )
        assertEquals("http://127.0.0.1:8080", authStore.getCredentials()!!.fullUrl())

        var threw = false
        try {
            AuthStore.sanitizeBaseUrl("http://insecure.example.com")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun identicalTokenReturnsFalseChangedTokenOrEmpIdReturnsTrue() {
        assertTrue(
            authStore.syncCredentials(
                accessToken = "tok-a",
                baseUrl = "https://api.example.com",
                endpointPath = "/sync",
                empId = "101"
            )
        )
        // Re-sending identical token -> false
        assertFalse(authStore.syncCredentials(accessToken = "tok-a"))

        // Sending different token -> true (preserves baseUrl/endpoint/empId)
        assertTrue(authStore.syncCredentials(accessToken = "tok-b"))
        val creds = authStore.getCredentials()!!
        assertEquals("tok-b", creds.accessToken)
        assertEquals("https://api.example.com", creds.baseUrl)
        assertEquals("/sync", creds.endpointPath)
        assertEquals("101", creds.empId)

        // Changing empId -> true
        assertTrue(authStore.syncCredentials(accessToken = "tok-b", empId = "102"))
        assertEquals("102", authStore.getCredentials()!!.empId)
    }

    @Test
    fun clearRemovesAllCredentials() {
        authStore.syncCredentials(
            accessToken = "tok-a",
            baseUrl = "https://api.example.com",
            endpointPath = "/sync",
            empId = "101"
        )
        assertNotNull(authStore.getCredentials())
        authStore.clear()
        assertNull(authStore.getCredentials())
    }
}
