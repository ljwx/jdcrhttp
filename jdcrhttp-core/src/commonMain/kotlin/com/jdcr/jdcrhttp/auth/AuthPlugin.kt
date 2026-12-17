package com.jdcr.jdcrhttp.auth

import com.jdcr.jdcrhttp.config.JdcrHttpConfigAuth
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.util.AttributeKey
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext

private val managedHeader = AttributeKey<Any>("jdcr.managedAuth")

@Suppress("DEPRECATION")
internal fun jdcrAuth(config: JdcrHttpConfigAuth) = createClientPlugin("JdcrAuth") {
    val session = config.session
    if (session != null) {
        client.attributes.put(sessionKey, session)
        session.attachClient()
        onClose { session.detachClient() }
    }
    val provider = config.provider
    val bearer = config.enableDefaultPlugin
    val key = if (bearer) HttpHeaders.Authorization else config.disableDefaultAndCustomKey ?: HttpHeaders.Authorization
    fun header(value: String) = if (bearer) "Bearer $value" else value

    on(Send) { request ->
        if (!request.shouldAuthenticate(config.enableTokenAll) || request.headers.contains(key)) {
            return@on proceed(request)
        }
        if (session != null && !session.accepts(request.url.build())) return@on proceed(request)
        val login = session?.login?.value
        currentCoroutineContext()[JdcrLoginBinding]?.ensureCurrent()
        val token = when {
            session != null -> login?.tokens?.accessToken
            provider != null -> provider()
            else -> JdcrHttpAuthUtils.getGlobalToken()
        }
        if (token.isNullOrBlank()) return@on proceed(request)
        request.headers[key] = header(token)
        request.attributes.put(managedHeader, login?.identity ?: Unit)
        val call = proceed(request)
        if (session == null || login == null || call.response.status != HttpStatusCode.Unauthorized ||
            !session.accepts(call.request.url) || !request.method.canReplay()
        ) return@on call
        val renewed = session.renew(login) ?: return@on call
        if (session.login.value?.identity !== login.identity) return@on call
        request.headers[key] = header(renewed.accessToken)
        proceed(request)
    }

    // 重定向由引擎前的最后一层再次核对，覆盖自定义认证头。
    on(SendingRequest) { request, _ ->
        val identity = request.attributes.getOrNull(managedHeader) ?: return@on
        if (session != null) {
            if (!session.accepts(request.url.build())) request.headers.remove(key)
            else if (session.login.value?.identity !== identity) throw CancellationException("登录身份已改变")
        }
    }
}

internal fun HttpMethod.canReplay() = this == HttpMethod.Get || this == HttpMethod.Head || this == HttpMethod.Options

private val sessionKey = AttributeKey<JdcrAuthSession>("jdcr.auth.session")

/** 延迟执行的操作在入队时捕获身份，发请求时仍取该身份最新的 token。 */
class JdcrLoginBinding internal constructor(private val session: JdcrAuthSession) :
    AbstractCoroutineContextElement(Key) {
    internal companion object Key : CoroutineContext.Key<JdcrLoginBinding>
    private val identity = session.login.value?.identity

    fun ensureCurrent() {
        if (session.login.value?.identity !== identity) throw CancellationException("登录身份已改变")
    }
}

fun HttpClient.bindLogin(): JdcrLoginBinding? =
    attributes.getOrNull(sessionKey)?.let(::JdcrLoginBinding)
