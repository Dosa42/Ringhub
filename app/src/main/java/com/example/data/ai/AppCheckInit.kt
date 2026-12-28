package com.example.data.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val CI_PLACEHOLDER_PROJECT_ID = "ringhub-ci-placeholder"

data class AppCheckDiagnostics(
    val mode: String = "UNINITIALIZED",
    val configured: Boolean = false,
    val isPlaceholderFirebase: Boolean = false,
    val detail: String = "App Check not initialized"
)

object AppCheckStatusHolder {
    @Volatile
    var current: AppCheckDiagnostics = AppCheckDiagnostics()
        internal set
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        val appOptions = runCatching { FirebaseApp.getInstance().options }.getOrNull()
        val isPlaceholder = appOptions?.projectId == CI_PLACEHOLDER_PROJECT_ID ||
            appOptions?.apiKey == "ci-placeholder-api-key"

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before DebugAppCheckProviderFactory reads it.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")

            AppCheckStatusHolder.current = if (isPlaceholder) {
                AppCheckDiagnostics(
                    mode = "PLACEHOLDER_PROJECT",
                    configured = false,
                    isPlaceholderFirebase = true,
                    detail = "CI placeholder google-services.json detected — add real GOOGLE_SERVICES_JSON secret to use Gemini"
                )
            } else {
                AppCheckDiagnostics(
                    mode = "DEBUG",
                    configured = true,
                    isPlaceholderFirebase = false,
                    detail = if (!debugToken.isNullOrEmpty()) {
                        "Debug App Check active (token supplied)"
                    } else {
                        "Debug App Check active (register device debug token in Firebase Console if HTTP 403 occurs)"
                    }
                )
            }
        } else {
            val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                    AppCheckStatusHolder.current = AppCheckDiagnostics(
                        mode = "RELEASE_RECAPTCHA",
                        configured = !isPlaceholder,
                        isPlaceholderFirebase = isPlaceholder,
                        detail = if (isPlaceholder) {
                            "Placeholder google-services.json detected"
                        } else {
                            "Release reCAPTCHA App Check active"
                        }
                    )
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                    AppCheckStatusHolder.current = AppCheckDiagnostics(
                        mode = "UNCONFIGURED",
                        configured = false,
                        isPlaceholderFirebase = isPlaceholder,
                        detail = "Release recaptcha_site_key is blank — Gemini requires reCAPTCHA Enterprise key in strings.xml"
                    )
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
                AppCheckStatusHolder.current = AppCheckDiagnostics(
                    mode = "UNCONFIGURED",
                    configured = false,
                    isPlaceholderFirebase = isPlaceholder,
                    detail = "Missing recaptcha_site_key in strings.xml — Release Gemini requests will fail App Check"
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
        AppCheckStatusHolder.current = AppCheckDiagnostics(
            mode = "ERROR",
            configured = false,
            isPlaceholderFirebase = false,
            detail = "App Check init error: ${e.message ?: "unknown"}"
        )
    }
}
