package com.hanestl.flule34

import android.content.Context
import android.content.pm.ApplicationInfo

// CI uses the ordinary debug APK on a disposable emulator. On a real device
// the same fixtures run in a separate regression APK. Never touch the daily app.
internal fun requireOfflineDebugApp(app: Context) {
    check(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    check(app.packageName in setOf(
        "com.hanestl.flule34.nativedebug",
        "com.hanestl.flule34.regression.nativedebug",
        "com.hanestl.flule34.perf.regression.nativedebug",
    )) { "Unexpected offline test target: ${app.packageName}" }
}
