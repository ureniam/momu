package com.momu.app.data

import android.content.Context
import android.content.SharedPreferences

class PrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("momu_prefs", Context.MODE_PRIVATE)

    var brokerUrl: String
        get() = prefs.getString("broker_url", DEFAULT_BROKER_URL) ?: DEFAULT_BROKER_URL
        set(value) = prefs.edit().putString("broker_url", value.trim().trimEnd('/')).apply()

    var directMode: Boolean
        get() = prefs.getBoolean("direct_mode", false)
        set(value) = prefs.edit().putBoolean("direct_mode", value).apply()

    var directUrl: String
        get() = prefs.getString("direct_url", "") ?: ""
        set(value) = prefs.edit().putString("direct_url", value.trim().trimEnd('/')).apply()

    var sessionToken: String
        get() = prefs.getString("session_token", "") ?: ""
        set(value) = prefs.edit().putString("session_token", value).apply()

    var username: String
        get() = prefs.getString("username", "") ?: ""
        set(value) = prefs.edit().putString("username", value).apply()

    var userRole: String
        get() = prefs.getString("user_role", "user") ?: "user"
        set(value) = prefs.edit().putString("user_role", value).apply()

    var rememberLogin: Boolean
        get() = prefs.getBoolean("remember_login", true)
        set(value) = prefs.edit().putBoolean("remember_login", value).apply()

    var hfToken: String
        get() = prefs.getString("hf_token", "") ?: ""
        set(value) = prefs.edit().putString("hf_token", value.trim()).apply()

    var hfUsername: String
        get() = prefs.getString("hf_username", "") ?: ""
        set(value) = prefs.edit().putString("hf_username", value).apply()

    var lastNotifiedReadySeq: Int
        get() = prefs.getInt("last_ready_seq", 0)
        set(value) = prefs.edit().putInt("last_ready_seq", value).apply()

    fun activeBaseUrl(): String {
        return if (directMode && directUrl.isNotBlank()) directUrl else brokerUrl
    }

    fun isLoggedIn(): Boolean = sessionToken.isNotBlank()

    fun clearSession() {
        prefs.edit().remove("session_token").remove("user_role").remove("hf_token").remove("hf_username").apply()
    }

    companion object {
        const val DEFAULT_BROKER_URL = "https://mk.momumo.shop"
    }
}
