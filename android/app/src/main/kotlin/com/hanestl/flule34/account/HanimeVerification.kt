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
        // Only test emptiness. Never read the password text or return it to Android.
        function emptyPassword(input) {
            if (input.required) return input.validity.valueMissing;
            input.required = true;
            try { return input.validity.valueMissing; } finally { input.required = false; }
        }
        function visible(input) {
            const style = getComputedStyle(input);
            return input.getClientRects().length > 0 && style.visibility === "visible" && style.opacity !== "0";
        }
        function fields() {
            if (window !== window.top || !official(new URL(location.href)) || document.querySelector("base[target]")) return null;
            const valid = Array.from(document.forms).filter(function (form) {
                return form.method === "post" && official(new URL(form.action)) &&
                    (!form.target || form.target === "_self") &&
                    !Array.from(form.elements).some(el => el.matches("[formaction],[formmethod],[formtarget],[name=password_confirmation]")) &&
                    form.querySelector("input[name=email]") && form.querySelector("input[name=password]");
            });
            if (valid.length !== 1) return null;
            const form = valid[0], email = form.elements.namedItem("email"), pass = form.elements.namedItem("password");
            if (!(email instanceof HTMLInputElement) || !(pass instanceof HTMLInputElement) ||
                !form.contains(email) || !form.contains(pass) || email.form !== form || pass.form !== form ||
                !["email", "text"].includes(email.type) || pass.type !== "password" || pass.autocomplete === "new-password" ||
                email.matches(":disabled") || pass.matches(":disabled") || email.readOnly || pass.readOnly ||
                !visible(email) || !visible(pass)) return null;
            return [email, pass];
        }
        const inputs = fields();
        if (!inputs) return false;
        if (!emptyPassword(inputs[1])) return "occupied";
        window.addEventListener("message", function receive(event) {
            if (event.source !== null || event.data !== "haru:login" || event.ports.length !== 1) return;
            window.removeEventListener("message", receive);
            const port = event.ports[0];
            const ready = fields();
            if (!ready || ready[0] !== inputs[0] || ready[1] !== inputs[1] || !emptyPassword(ready[1])) { port.close(); return; }
            port.postMessage("ready");
            port.onmessage = function (result) {
                port.close();
                const current = fields();
                if (!current || current[0] !== inputs[0] || current[1] !== inputs[1]) return;
                const values = JSON.parse(result.data);
                if (!emptyPassword(current[1]) || (current[0].value && current[0].value !== values[0])) return;
                current[0].value = values[0];
                current[1].value = values[1];
                current.forEach(function (input) { input.dispatchEvent(new Event("input", { bubbles: true })); });
            };
        });
        return true;
    })()
"""

internal fun LoginDraft.webVerification(site: Site): HanimeVerification? =
    if (site == Site.HANIME && email.isNotBlank() && password.isNotEmpty()) HanimeVerification(this) else null

internal class HanimeVerification(private val draft: LoginDraft) {
    private val generation = draft.generation
    private var consumed = false
    private var probe: Any? = null
    private var pending: WebMessagePort? = null

    private fun reset() {
        probe = null
        pending?.close()
        pending = null
    }

    fun close() {
        consumed = true
        reset()
    }

    fun onNavigation(url: String) {
        reset()
        if (url.toHttpUrlOrNull()?.isHanimeLogin() != true) consumed = true
    }

    fun prepare(view: WebView, current: () -> Boolean) {
        fun eligible() = generation == draft.generation && draft.email.isNotBlank() && draft.password.isNotEmpty() &&
            current() && view.url?.toHttpUrlOrNull()?.isHanimeLogin() == true
        if (consumed || probe != null || !eligible()) return
        val attempt = Any()
        probe = attempt
        view.evaluateJavascript(prepareLogin) { ready ->
            if (attempt !== probe) return@evaluateJavascript
            probe = null
            if (consumed || !eligible()) return@evaluateJavascript
            if (ready == "\"occupied\"") close()
            if (ready != "true") return@evaluateJavascript
            consumed = true
            val ports = view.createWebMessageChannel()
            pending = ports[0]
            ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    // Android may wrap the callback port in a new platform object.
                    if (pending !== ports[0]) return
                    try {
                        if (message.data != "ready" || !eligible()) return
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
