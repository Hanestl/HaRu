package com.hanestl.flule34.account

import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogoutIsolationTest {
    @Test fun logoutClearsOnlySelectedTestOrigin() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName.endsWith(".nativedebug"))
        val manager = CookieManager.getInstance()
        val first = "https://first.example.invalid/".toHttpUrl()
        val second = "https://second.example.invalid/".toHttpUrl()
        try {
            manager.setCookie(first.toString(), "demo=one; Path=/; Secure; HttpOnly")
            manager.setCookie(first.toString(), "sample=A; Domain=first.example.invalid; Path=/; Secure")
            manager.setCookie(second.toString(), "demo=two; Path=/; Secure; HttpOnly")
            manager.flush()
            assertTrue(manager.getCookie(first.toString()).orEmpty().contains("demo=one"))
            assertTrue(manager.getCookie(first.toString()).orEmpty().contains("sample=A"))
            clearSiteCookies(first)
            assertTrue(manager.getCookie(first.toString()).isNullOrBlank())
            assertTrue(manager.getCookie(second.toString()).orEmpty().contains("demo=two"))
        } finally {
            clearSiteCookies(first)
            clearSiteCookies(second)
        }
    }
}
