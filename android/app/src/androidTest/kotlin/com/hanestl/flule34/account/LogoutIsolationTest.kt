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
        val login = "https://www.first.example.invalid/login/"
        try {
            manager.setCookie(first.toString(), "demo=one; Path=/; Secure; HttpOnly")
            manager.setCookie(first.toString(), "sample=A; Domain=first.example.invalid; Path=/; Secure")
            manager.setCookie(login, "scoped=one; Path=/login; Secure; HttpOnly")
            manager.setCookie(login, "only=one; Path=/login/; Secure")
            manager.setCookie(second.toString(), "demo=two; Path=/; Secure; HttpOnly")
            manager.flush()
            assertTrue(manager.getCookie(first.toString()).orEmpty().contains("demo=one"))
            assertTrue(manager.getCookie(first.toString()).orEmpty().contains("sample=A"))
            assertTrue(manager.getCookie(login).orEmpty().contains("scoped=one"))
            assertTrue(manager.getCookie(login).orEmpty().contains("only=one"))
            clearSiteCookies(first)
            assertTrue(manager.getCookie(first.toString()).isNullOrBlank())
            assertTrue(manager.getCookie(login).isNullOrBlank())
            assertTrue(manager.getCookie(second.toString()).orEmpty().contains("demo=two"))
        } finally {
            clearSiteCookies(first)
            clearSiteCookies(second)
        }
    }
}
