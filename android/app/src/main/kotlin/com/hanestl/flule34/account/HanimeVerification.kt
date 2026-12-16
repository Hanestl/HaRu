package com.hanestl.flule34.account

import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import androidx.core.net.toUri
import com.hanestl.flule34.Site
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray

// No credentials in script source, URLs or window broadcasts. The official document receives a
// one-use message port only after both the document and its POST destination have been checked.
private val prepareLogin = """
    (function () {
        function official(url) {
            return url.origin === "${Site.HANIME.base}" && !url.username && !url.password &&
                (url.pathname === "/login" || url.pathname === "/login/");
        }
        function fields() {
            if (window !== window.top || !official(new URL(location.href))) return null;
            const valid = Array.from(document.forms).filter(function (form) {
                return form.method === "post" && official(new URL(form.action)) &&
                    !form.querySelector("[formaction], [formmethod], [name=password_confirmation]") &&
                    form.querySelector("input[name=email]") && form.querySelector("input[name=password]");
            });
            if (valid.length !== 1) return null;
            const form = valid[0], email = form.elements.namedItem("email"), pass = form.elements.namedItem("password");
            if (!(email instanceof HTMLInputElement) || !(pass instanceof HTMLInputElement) ||
                !["email", "text"].includes(email.type) || pass.type !== "password" ||
                email.disabled || pass.disabled || email.readOnly || pass.readOnly || pass.value) return null;
            return [email, pass];
        }
        const inputs = fields();
        if (!inputs) return false;
        window.addEventListener("message", function receive(event) {
            if (event.source !== null || event.data !== "haru:login" || event.ports.length !== 1) return;
            window.removeEventListener("message", receive);
            const port = event.ports[0];
            const ready = fields();
            if (!ready || ready[0] !== inputs[0] || ready[1] !== inputs[1]) { port.close(); return; }
            port.postMessage("ready");
            port.onmessage = function (result) {
                port.close();
                const current = fields();
                if (!current || current[0] !== inputs[0] || current[1] !== inputs[1]) return;
                const values = JSON.parse(result.data);
                if (current[0].value && current[0].value !== values[0]) return;
                current[0].value = values[0];
                current[1].value = values[1];
                current.forEach(function (input) { input.dispatchEvent(new Event("input", { bubbles: true })); });
            };
        });
        return true;
    })()
"""

internal class HanimeVerification(private val draft: LoginDraft) {
    private var consumed = false
    private var pending: WebMessagePort? = null

    fun close() {
        pending?.close()
        pending = null
    }

    fun onNavigation(url: String) {
        close()
        if (url.toHttpUrlOrNull()?.isHanimeLogin() != true) consumed = true
    }

    fun prepare(view: WebView, current: () -> Boolean) {
        if (consumed || view.url?.toHttpUrlOrNull()?.isHanimeLogin() != true || !current()) return
        view.evaluateJavascript(prepareLogin) { ready ->
            if (consumed || ready != "true" || !current() || view.url?.toHttpUrlOrNull()?.isHanimeLogin() != true) {
                return@evaluateJavascript
            }
            consumed = true
            if (draft.email.isBlank() || draft.password.isEmpty()) return@evaluateJavascript
            val ports = view.createWebMessageChannel()
            pending = ports[0]
            ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    // Android may wrap the callback port in a new platform object.
                    if (pending !== ports[0]) return
                    try {
                        if (message.data != "ready" || !current() || view.url?.toHttpUrlOrNull()?.isHanimeLogin() != true ||
                            draft.email.isBlank() || draft.password.isEmpty()) return
                        val values = JSONArray().put(draft.email.trim()).put(draft.password)
                        port.postMessage(WebMessage(values.toString()))
                    } finally {
                        this@HanimeVerification.close()
                    }
                }
            })
            view.postWebMessage(WebMessage("haru:login", arrayOf(ports[1])), Site.HANIME.base.toUri())
        }
    }
}
