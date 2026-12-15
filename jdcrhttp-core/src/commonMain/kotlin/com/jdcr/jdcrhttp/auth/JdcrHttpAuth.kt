package com.jdcr.jdcrhttp.auth

import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.util.AttributeKey
import kotlinx.coroutines.flow.MutableStateFlow

internal val NeedAuthTokenKey = AttributeKey<Boolean>("needAuthToken")
internal val CurrentApiRequireAuthTokenKey = AttributeKey<Boolean>("currentRequireAuthToken")

fun HttpRequestBuilder.currentApiRequestAuthToken() {
    attributes.put(CurrentApiRequireAuthTokenKey, true)
}

fun HttpRequestBuilder.needAuthToken() {
    attributes.put(NeedAuthTokenKey, true)
}

fun HttpRequestBuilder.excludeAuthToken() {
    attributes.put(NeedAuthTokenKey, false)
}

internal fun HttpRequestBuilder.isCurrentApiRequestAuthToken(): Boolean {
    return this.attributes.getOrNull(CurrentApiRequireAuthTokenKey) == true
}

internal fun HttpRequestBuilder.isNeedToken(): Boolean {
    return this.attributes.getOrNull(NeedAuthTokenKey) == true
}

internal fun HttpRequestBuilder.isExcludeToken(): Boolean {
    return this.attributes.getOrNull(NeedAuthTokenKey) == false
}

@Deprecated("请使用每个服务独立的 JdcrAuthSession")
object JdcrHttpAuthUtils {

    private val token: MutableStateFlow<String?> = MutableStateFlow(null)

    private val refreshToken: MutableStateFlow<String?> = MutableStateFlow(null)

    fun setGlobalToken(token: String?) {
        this.token.value = token
    }

    fun getGlobalToken(): String? {
        return token.value
    }

    fun setGlobalRefreshToken(refresh: String?) {
        this.refreshToken.value = refresh
    }

    fun getGlobalRefreshToken(): String? {
        return refreshToken.value
    }

    fun getHeaderToken(providerToken: String?): String? {
        return providerToken ?: token.value
    }

    fun getHeaderRefreshToken(providerRefreshToken: String?): String? {
        return providerRefreshToken ?: refreshToken.value
    }

    fun getBearerTokens(token: String?, refresh: String?): BearerTokens? {
        val headerToken = getHeaderToken(token)
        val headerRefresh = getHeaderRefreshToken(refresh)
        return if (headerToken == null) {
            null
        } else {
            BearerTokens(headerToken, headerRefresh ?: "")
        }
    }

}

internal fun HttpRequestBuilder.shouldAuthenticate(all: Boolean): Boolean =
    !isCurrentApiRequestAuthToken() && !isExcludeToken() && (all || isNeedToken())
