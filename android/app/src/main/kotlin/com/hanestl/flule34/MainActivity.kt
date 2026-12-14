package com.hanestl.flule34

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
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

    override fun attachBaseContext(base: Context) {
        val language = base.getSharedPreferences("haru", MODE_PRIVATE).getString("language", "system")
        attachedLanguage = language
        super.attachBaseContext(base.withHaruLanguage(language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
