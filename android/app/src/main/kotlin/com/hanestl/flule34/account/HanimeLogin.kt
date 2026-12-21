package com.hanestl.flule34.account

import com.hanestl.flule34.Site
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

private val loginUrl = (Site.HANIME.base + "/login").toHttpUrl()

internal fun HttpUrl.isHanimeLogin(): Boolean = isHttps && host == loginUrl.host && port == loginUrl.port &&
    username.isEmpty() && password.isEmpty() && encodedPath in setOf("/login", "/login/")
