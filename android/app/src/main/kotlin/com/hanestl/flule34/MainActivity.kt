package com.hanestl.flule34

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import java.util.Locale
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun Context.withHaruLanguage(language: String?): Context {
    val tag = when (language) {
        "zh", "en", "ja", "ko" -> language
        else -> return this
    }
    if (resources.configuration.locales[0].toLanguageTag() == tag) return this
    return createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(tag)) })
}

internal fun HaruApp.localizedContext(): Context = withHaruLanguage(prefs.getString("language", "system"))

class MainActivity : ComponentActivity() {
    private var attachedLanguage: String? = null
    internal val idleWindow = MutableStateFlow(IdleWindow())

    override fun onResume() {
        super.onResume()
        idleWindow.update { it.copy(resumed = true, focused = hasWindowFocus(), revision = it.revision + 1) }
    }

    override fun onPause() {
        idleWindow.update { it.copy(resumed = false, touching = false) }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        idleWindow.update { it.copy(focused = hasFocus, touching = false, revision = it.revision + 1) }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        idleWindow.update { it.copy(revision = it.revision + 1) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> idleWindow.update { it.copy(touching = true) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> idleWindow.update { it.copy(touching = false) }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun attachBaseContext(base: Context) {
        val language = base.getSharedPreferences("haru", MODE_PRIVATE).getString("language", "system")
        attachedLanguage = language
        super.attachBaseContext(base.withHaruLanguage(language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prepareLegacyFocusRoot()
        enableEdgeToEdge()
        lifecycleScope.launch {
            val app = application as HaruApp
            app.ready.first { it }
            // The activity context may have been created before the first legacy import.
            if (attachedLanguage != app.prefs.getString("language", "system")) {
                recreate()
            } else {
                setContent { HaruRoot() }
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_COMMIT = BuildConfig.APPLICATION_ID + ".UPDATE_INSTALL_COMMIT"
        const val UPDATER_LOG_TAG = "HaruUpdater"
    }
}

// Before Android 9, clearing a field can give focus straight back to the first
// Compose input. Let the content frame accept that fallback without opening the IME.
internal fun ComponentActivity.prepareLegacyFocusRoot() {
    if (android.os.Build.VERSION.SDK_INT >= 28) return
    val content = window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content)
    content.isFocusableInTouchMode = true
    content.descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
    content.requestFocus()
}
