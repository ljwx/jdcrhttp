package com.jdcr.jdcrhttp.auth

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class JdcrTokens(val accessToken: String, val refreshToken: String? = null) {
    init { require(accessToken.isNotBlank()) }
    override fun toString() = "JdcrTokens(****)"
}

/** 每次登录都有独立身份。同一身份刷新 token 不改变登录代次。 */
class JdcrAuthSession(
    origin: String,
    initial: JdcrTokens? = null,
    private val refresh: (suspend (JdcrTokens) -> JdcrTokens?)? = null,
) {
    private val server = Url(origin).also {
        require(it.protocol == URLProtocol.HTTPS || it.protocol == URLProtocol.HTTP)
        require(it.host.isNotBlank() && "://" in origin)
    }

    class Login internal constructor(val tokens: JdcrTokens, internal val identity: Any = Any()) {
        internal val pending = MutableStateFlow<CompletableDeferred<JdcrTokens?>?>(null)
    }

    private val current = MutableStateFlow(initial?.let { Login(it) })
    val login = current.asStateFlow()

    fun signIn(tokens: JdcrTokens) { current.value = Login(tokens) }
    fun signOut() { current.value = null }

    internal fun accepts(url: Url) =
        url.protocol == server.protocol && url.host == server.host && url.port == server.port

    /** 回调返回 null 表示凭据失效。临时故障抛异常，保留当前登录态。 */
    internal suspend fun renew(sent: Login): JdcrTokens? {
        val update = refresh ?: return null
        val attempt = CompletableDeferred<JdcrTokens?>()
        while (true) {
            val active = current.value ?: return null
            if (active.identity !== sent.identity) return null
            if (active !== sent) return active.tokens
            sent.pending.value?.let { return it.await() }
            if (sent.pending.compareAndSet(null, attempt)) break
        }
        try {
            if (current.value === sent) {
                val refreshed = update(sent.tokens)
                currentCoroutineContext().ensureActive()
                current.compareAndSet(sent, refreshed?.let { Login(it, sent.identity) })
            }
            val result = current.value?.takeIf { it.identity === sent.identity }?.tokens
            attempt.complete(result)
            return result
        } catch (error: Throwable) {
            attempt.completeExceptionally(error)
            throw error
        } finally {
            sent.pending.value = null
        }
    }
}
