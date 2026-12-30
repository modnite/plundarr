package dev.arrhub.api

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Outside the house a server only sends the player on to where its films really are. The player asks again for every skip,
 * so each one made a trip out and back first. This remembers the way and goes straight there, until that stops working.
 */
class StraightRoute : Interceptor {
    private val ways = object : LinkedHashMap<HttpUrl, HttpUrl>() {
        override fun removeEldestEntry(eldest: Map.Entry<HttpUrl, HttpUrl>) = size > 16
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val asked = chain.request()
        if (asked.method != "GET") return chain.proceed(asked)
        synchronized(ways) { ways[asked.url] }?.let { to ->
            try {
                val answer = chain.proceed(straight(asked, to))
                if (answer.isSuccessful) return answer
                answer.close()
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
            }
            synchronized(ways) { ways.remove(asked.url) }
        }
        val answer = chain.proceed(asked)
        val end = answer.request.url
        if (answer.isSuccessful && end.host != asked.url.host) synchronized(ways) { ways[asked.url] = end }
        return answer
    }

    companion object {
        /** The same piece of the film at its real address. The sign-in stays behind, as OkHttp does when it follows by itself. */
        fun straight(asked: Request, to: HttpUrl): Request = asked.newBuilder().url(to).removeHeader("Authorization").build()
    }
}
