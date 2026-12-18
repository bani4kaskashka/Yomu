package app.yomu.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

object Net {
    /** An honest client name; nhentai's API asks for a descriptive one. */
    const val USER_AGENT = "Yomu/1.0 (desktop reader app)"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder().header("User-Agent", USER_AGENT)
                // nw=1 skips the content-warning interstitial, sl=dm_2 asks for the "extended" listing with tags.
                if (req.url.host == "e-hentai.org") b.header("Cookie", "nw=1; sl=dm_2")
                chain.proceed(b.build())
            }
            .build()
    }

    suspend fun get(url: String): String = call(Request.Builder().url(url).build())

    suspend fun postJson(url: String, json: String): String =
        call(Request.Builder().url(url).post(json.toRequestBody("application/json".toMediaType())).build())

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw SourceException(
                        when (resp.code) {
                            429 -> "Too many requests. Wait a minute and try again."
                            403 -> "${req.url.host} refused the request (403)."
                            404 -> "Not found (404). It may have been removed."
                            else -> "${req.url.host} answered with error ${resp.code}."
                        }
                    )
                }
                body
            }
        } catch (e: IOException) {
            throw SourceException("Network error: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
