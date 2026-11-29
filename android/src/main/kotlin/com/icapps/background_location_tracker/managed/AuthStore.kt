package com.icapps.background_location_tracker.managed

import android.content.Context
import org.json.JSONObject
import java.net.URI

internal data class StoredCredentials(
    val baseUrl: String,
    val endpointPath: String,
    val accessToken: String,
    val empId: String,
    val headers: Map<String, String>
) {
    fun fullUrl(): String {
        return if (endpointPath.isEmpty()) baseUrl else "$baseUrl$endpointPath"
    }
}

internal class AuthStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    /**
     * Updates stored credentials. Omitted nullable parameters keep their previously stored values.
     * Returns true only when accessToken, empId, baseUrl, endpointPath, or headers changed.
     */
    @Synchronized
    fun syncCredentials(
        accessToken: String,
        baseUrl: String? = null,
        endpointPath: String? = null,
        empId: String? = null,
        headers: Map<String, String>? = null
    ): Boolean {
        val currentBaseUrl = prefs.getString(KEY_BASE_URL, "") ?: ""
        val currentEndpointPath = prefs.getString(KEY_ENDPOINT_PATH, "") ?: ""
        val currentToken = prefs.getString(KEY_ACCESS_TOKEN, "") ?: ""
        val currentEmpId = prefs.getString(KEY_EMP_ID, "") ?: ""
        val currentHeaders = decodeHeaders(prefs.getString(KEY_HEADERS_JSON, null))

        val nextBaseUrl = if (baseUrl != null) sanitizeBaseUrl(baseUrl) else currentBaseUrl
        val nextEndpointPath = if (endpointPath != null) {
            normalizeEndpointPath(endpointPath)
        } else {
            currentEndpointPath
        }
        val nextToken = accessToken.trim()
        val nextEmpId = empId?.trim() ?: currentEmpId
        val nextHeaders = headers?.let { sanitizeHeaders(it) } ?: currentHeaders

        val changed = nextBaseUrl != currentBaseUrl ||
            nextEndpointPath != currentEndpointPath ||
            nextToken != currentToken ||
            nextEmpId != currentEmpId ||
            nextHeaders != currentHeaders

        if (changed) {
            prefs.edit()
                .putString(KEY_BASE_URL, nextBaseUrl)
                .putString(KEY_ENDPOINT_PATH, nextEndpointPath)
                .putString(KEY_ACCESS_TOKEN, nextToken)
                .putString(KEY_EMP_ID, nextEmpId)
                .putString(KEY_HEADERS_JSON, encodeHeaders(nextHeaders))
                .apply()
        }
        return changed
    }

    @Synchronized
    fun getCredentials(): StoredCredentials? {
        val baseUrl = prefs.getString(KEY_BASE_URL, null)?.trim().orEmpty()
        if (baseUrl.isEmpty()) return null
        return StoredCredentials(
            baseUrl = baseUrl,
            endpointPath = prefs.getString(KEY_ENDPOINT_PATH, "") ?: "",
            accessToken = prefs.getString(KEY_ACCESS_TOKEN, "") ?: "",
            empId = prefs.getString(KEY_EMP_ID, "") ?: "",
            headers = decodeHeaders(prefs.getString(KEY_HEADERS_JSON, null))
        )
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        internal const val PREFS_NAME = "background_location_tracker_auth"

        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ENDPOINT_PATH = "endpoint_path"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_EMP_ID = "emp_id"
        private const val KEY_HEADERS_JSON = "custom_headers_json"

        fun sanitizeBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("baseUrl must not be blank")
            }
            val uri = try {
                URI(trimmed)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid baseUrl: $rawUrl", e)
            }
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            val isAllowedScheme = when (scheme) {
                "https" -> !host.isNullOrBlank()
                "http" -> host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
                else -> false
            }
            if (!isAllowedScheme) {
                throw IllegalArgumentException("baseUrl must use https (or localhost http for testing)")
            }
            return trimmed
        }

        fun normalizeEndpointPath(rawPath: String): String {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty() || trimmed == "/") return ""
            return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        }

        fun sanitizeHeaders(raw: Map<String, String>): Map<String, String> {
            val out = linkedMapOf<String, String>()
            raw.forEach { (k, v) ->
                val key = k.trim()
                if (key.isEmpty()) return@forEach
                val lower = key.lowercase()
                if (lower == "content-type") return@forEach
                out[key] = v.trim()
            }
            return out
        }

        private fun encodeHeaders(headers: Map<String, String>): String {
            val json = JSONObject()
            headers.forEach { (k, v) -> json.put(k, v) }
            return json.toString()
        }

        private fun decodeHeaders(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return try {
                val json = JSONObject(raw)
                val map = linkedMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    map[key] = json.optString(key, "")
                }
                map
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }
}
