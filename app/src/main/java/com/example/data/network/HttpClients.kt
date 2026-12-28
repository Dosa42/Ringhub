package com.example.data.network

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object HttpClients {

    /**
     * Automatically injects `ngrok-skip-browser-warning: 1` on any request targeting
     * an ngrok host so ngrok never returns an HTML interstitial warning page.
     */
    val ngrokHeaderInterceptor = Interceptor { chain ->
        val original = chain.request()
        val host = original.url.host.lowercase()
        val updated = if (host.contains("ngrok")) {
            original.newBuilder()
                .header("ngrok-skip-browser-warning", "1")
                .build()
        } else {
            original
        }
        chain.proceed(updated)
    }

    /**
     * Unrestricted client for long-running shell commands, MCP calls, SSE streams,
     * and multi-hundred-MB file transfers. Zero read/write/call timeouts.
     */
    val commandClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10_000, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(ngrokHeaderInterceptor)
            .build()
    }

    /**
     * Fast parallel probe client ONLY for discovering active backup routes
     * (Tailscale, LAN, USB, ngrok) within 1500ms connect window.
     */
    val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .writeTimeout(1500, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .addInterceptor(ngrokHeaderInterceptor)
            .build()
    }
}
