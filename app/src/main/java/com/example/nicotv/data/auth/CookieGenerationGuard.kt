package com.example.nicotv.data.auth

import okhttp3.Interceptor

/**
 * Keeps a response to a request sent under one account out of another account's jar.
 *
 * The shared client has one [CookieStore] that [CookieStore.switchTo] repoints between accounts. A response that
 * arrives after a switch would otherwise have its Set-Cookie saved into the new account's jar (OkHttp's
 * BridgeInterceptor calls `saveFromResponse` after the network interceptors return). So:
 * - [tagger] (application interceptor, i.e. before BridgeInterceptor loads the request's cookies) tags the request
 *   with the jar's [CookieStore.generation];
 * - [guard] (network interceptor) strips Set-Cookie from the response if the generation changed since then.
 *
 * Tagging before the cookies are loaded errs on the safe side: a switch in between also strips (at worst a cookie
 * such as `domand_bid` is not kept, and the next request gets a new one). Recording the generation in the network
 * interceptor instead would miss a switch during connect (TCP/TLS), after the cookies were already chosen.
 * WebSocket calls skip network interceptors in OkHttp, so the live socket is unaffected; Media3 and Coil requests
 * are ordinary calls and only lose Set-Cookie in the stale case.
 */
class CookieGenerationGuard(private val store: CookieStore) {

    private class Tag(val generation: Long)

    val tagger = Interceptor { chain ->
        val request = chain.request()
        if (request.tag(Tag::class.java) != null) {
            chain.proceed(request)
        } else {
            chain.proceed(request.newBuilder().tag(Tag::class.java, Tag(store.generation)).build())
        }
    }

    val guard = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        val sent = chain.request().tag(Tag::class.java)?.generation
        if (isStale(sent, store.generation) && response.headers("Set-Cookie").isNotEmpty()) {
            response.newBuilder().removeHeader("Set-Cookie").build()
        } else {
            response
        }
    }

    companion object {
        /** True when a request tagged with [sent] (null = untagged, left alone) started before the current jar. */
        fun isStale(sent: Long?, current: Long): Boolean = sent != null && sent != current
    }
}
