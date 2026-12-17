package com.jdcr.jdcrhttp.auth

import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

class JdcrTokens(val accessToken: String, val refreshToken: String? = null) {
    init { require(accessToken.isNotBlank()) }
    override fun toString() = "JdcrTokens(****)"
}

/**
 * 每次登录都有独立身份。同一身份刷新 token 不改变登录代次。
 * [refresh] 在会话的默认调度器执行。单个请求取消只结束自己的等待，
 * 换号、退出或关闭最后一个关联客户端会请求取消刷新。
 */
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
        internal val pending = MutableStateFlow<Deferred<JdcrTokens?>?>(null)
    }

    private val current = MutableStateFlow(initial?.let { Login(it) })
    val login = current.asStateFlow()

    // 同一个登录会话可装在多个客户端上。最后一个客户端关闭才结束本轮作用域。
    private data class Clients(val count: Int, val scope: CoroutineScope)
    private val clients = MutableStateFlow<Clients?>(null)

    internal fun attachClient() {
        clients.update { group ->
            group?.copy(count = group.count + 1) ?: Clients(1, CoroutineScope(SupervisorJob() + Dispatchers.Default))
        }
    }

    internal fun detachClient() {
        val previous = clients.getAndUpdate { group ->
            if (group == null || group.count == 1) null else group.copy(count = group.count - 1)
        }
        if (previous?.count == 1) previous.scope.cancel()
    }

    fun signIn(tokens: JdcrTokens) = replaceLogin(Login(tokens))
    fun signOut() = replaceLogin(null)

    private fun replaceLogin(login: Login?) {
        val previous = current.getAndUpdate { login }
        previous?.pending?.value?.cancel()
    }

    internal fun accepts(url: Url) =
        url.protocol == server.protocol && url.host == server.host && url.port == server.port

    /** 回调返回 null 表示凭据失效。临时故障抛异常，保留当前登录态。 */
    internal suspend fun renew(sent: Login): JdcrTokens? {
        val update = refresh ?: return null
        val scope = clients.value?.scope ?: return null
        while (true) {
            val active = current.value ?: return null
            if (active.identity !== sent.identity) return null
            if (active !== sent) return active.tokens
            scope.ensureActive()
            val pending = sent.pending.value
            if (pending != null) {
                if (!pending.isCancelled) return awaitRefresh(sent, pending)
                // 旧客户端已关闭，但其刷新可能仍在清理。新客户端无需等待它退出。
                sent.pending.compareAndSet(pending, null)
                continue
            }

            // 先登记再启动，竞争失败的协程绝不调用刷新接口。
            val attempt = scope.async(start = CoroutineStart.LAZY) {
                // 登记前另一轮可能已经完成，迟到的请求复用同一身份的新凭据。
                val latest = current.value
                if (latest !== sent) return@async latest?.takeIf { it.identity === sent.identity }?.tokens
                val refreshed = update(sent.tokens)
                currentCoroutineContext().ensureActive()
                if (current.compareAndSet(sent, refreshed?.let { Login(it, sent.identity) })) refreshed else null
            }
            if (!sent.pending.compareAndSet(null, attempt)) {
                attempt.cancel()
                continue
            }
            attempt.invokeOnCompletion { sent.pending.compareAndSet(attempt, null) }
            return awaitRefresh(sent, attempt)
        }
    }

    private suspend fun awaitRefresh(sent: Login, attempt: Deferred<JdcrTokens?>): JdcrTokens? =
        try {
            attempt.await()
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            // 退出或换号保留原始 401。调用者取消、刷新超时仍向外传播。
            if (current.value?.identity === sent.identity) throw cancel
            null
        }
}
