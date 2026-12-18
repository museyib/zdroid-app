package az.inci.zdroid.api

import az.inci.zdroid.data.SessionStore
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST

/**
 * Builds the API for the server address in the session (rebuilt when it changes). Every request
 * carries the app version (the API answers 426 to versions it no longer supports) and, once signed
 * in, the access token. A 401 renews the access token once with the refresh token; if that fails
 * too, the session has ended and [onSessionExpired] is called.
 */
class ApiClient(
    private val session: SessionStore,
    private val appVersion: Int,
    /** Failed calls, for the device log: method, path, status and error code, never bodies or tokens. */
    private val log: (String) -> Unit = {},
    private val onSessionExpired: () -> Unit,
) {
    @Volatile
    private var cached: Pair<String, ZDroidApi>? = null

    fun api(): ZDroidApi {
        val url = baseUrl(session.serverUrl)
        cached?.let { (u, api) -> if (u == url) return api }
        synchronized(this) {
            cached?.let { (u, api) -> if (u == url) return api }
            val api = build(url)
            cached = url to api
            return api
        }
    }

    private fun build(url: String): ZDroidApi {
        val versionHeader = Interceptor { chain ->
            chain.proceed(chain.request().newBuilder().header(APP_VERSION_HEADER, appVersion.toString()).build())
        }
        val failures = Interceptor { chain ->
            val r = chain.request()
            val call = "${r.method} ${r.url.encodedPath}"
            try {
                chain.proceed(r).also { resp ->
                    if (resp.code >= 400 && resp.code != 401) {
                        val code = runCatching { ERROR_CODE.find(resp.peekBody(4096).string())?.groupValues?.get(1) }.getOrNull()
                        log("$call -> ${resp.code}" + (code?.let { " $it" } ?: ""))
                    }
                }
            } catch (e: java.io.IOException) {
                log("$call failed: ${e.javaClass.simpleName}: ${e.message}")
                throw e
            }
        }
        // Token renewal uses its own client: no bearer token, no authenticator, synchronous call.
        val plain = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(versionHeader)
            .addInterceptor(failures)
            .build()
        val refresher = Retrofit.Builder().baseUrl(url).client(plain)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(RefreshApi::class.java)

        val client = plain.newBuilder()
            .addInterceptor(BearerInterceptor(session))
            .authenticator(TokenAuthenticator(session, refresher, onSessionExpired))
            .build()
        return Retrofit.Builder().baseUrl(url).client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(ZDroidApi::class.java)
    }

    /** Synchronous refresh, so it can run inside OkHttp's authenticator. */
    interface RefreshApi {
        @POST("api/v1/auth/refresh")
        fun refresh(@Body body: RefreshRequest): Call<TokenPair>
    }

    class BearerInterceptor(private val session: SessionStore) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val token = session.accessToken
            if (token == null || request.header("Authorization") != null || request.url.encodedPath.contains("/auth/")) {
                return chain.proceed(request)
            }
            return chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
        }
    }

    class TokenAuthenticator(
        private val session: SessionStore,
        private val refresher: RefreshApi,
        private val onSessionExpired: () -> Unit,
    ) : Authenticator {
        private val lock = Any()

        override fun authenticate(route: Route?, response: Response): Request? {
            val sent = response.request.header("Authorization")?.removePrefix("Bearer ") ?: return null
            if (response.priorResponse != null) {
                return null   // already retried once with a new token
            }
            synchronized(lock) {
                val current = session.accessToken
                if (current != null && current != sent) {
                    return withToken(response.request, current)   // renewed meanwhile by another call
                }
                val refreshToken = session.refreshToken ?: return expired()
                val renewed = try {
                    refresher.refresh(RefreshRequest(refreshToken)).execute()
                } catch (_: IOException) {
                    return null   // offline: keep the session, the call fails as a network error
                }
                val pair = renewed.body()
                if (!renewed.isSuccessful || pair == null) {
                    return if (renewed.code() in 400..499) expired() else null
                }
                session.accessToken = pair.accessToken
                session.refreshToken = pair.refreshToken
                return withToken(response.request, pair.accessToken)
            }
        }

        private fun expired(): Request? {
            session.clearTokens()
            onSessionExpired()
            return null
        }

        private fun withToken(request: Request, token: String) =
            request.newBuilder().header("Authorization", "Bearer $token").build()
    }

    companion object {
        const val APP_VERSION_HEADER = "X-App-Version"
        private val ERROR_CODE = Regex(""""code"\s*:\s*"([A-Za-z0-9_.-]{1,64})"""")

        /** "host:8080" or "http://host:8080/" -> "http://host:8080/". */
        fun baseUrl(server: String): String {
            val s = server.trim().ifEmpty { "http://localhost:8080" }
            val withScheme = if (s.startsWith("http://") || s.startsWith("https://")) s else "http://$s"
            return if (withScheme.endsWith("/")) withScheme else "$withScheme/"
        }
    }
}
