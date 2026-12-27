package com.example.data.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * ChatMe v1.7 clients: GIPHY proxy, link previews and location messages.
 *
 * Everything network-facing goes through the chatme-storage Worker with the
 * user's Firebase ID token (same pattern as [ChatMeCloudClient]); no GIPHY
 * key, vault key or raw storage API link ever lives in the app.
 */

// ---------------------------------------------------------------------------
// GIPHY
// ---------------------------------------------------------------------------

data class GiphyItem(
    val id: String,
    val title: String,
    /** Small animated preview for grids (fixed_width / preview rendition). */
    val previewUrl: String,
    /** Full-size GIF/sticker URL to send in chat. */
    val fullUrl: String,
    val width: Int,
    val height: Int
)

/**
 * Worker returned HTTP 503 for /api/giphy/ endpoints — the GIPHY key secret has not
 * been set on the Worker yet. Distinguishable so the picker can show a
 * "setup pending" state instead of a generic error.
 */
class GiphyNotConfiguredException(
    message: String = "GIF search setup pending"
) : IOException(message)

// ---------------------------------------------------------------------------
// Link previews
// ---------------------------------------------------------------------------

data class LinkPreview(
    val url: String,
    val title: String,
    val description: String,
    val imageUrl: String?,
    val siteName: String?
)

// ---------------------------------------------------------------------------
// Location messages
// ---------------------------------------------------------------------------

data class SharedLocation(
    val lat: Double,
    val lng: Double,
    /** Epoch ms when live sharing ends; null for a static location. */
    val liveUntilMs: Long? = null
) {
    val isLive: Boolean get() = liveUntilMs != null
    fun isLiveActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        liveUntilMs != null && liveUntilMs > nowMs
}

object V17Clients {

    private const val TAG = "V17Clients"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    // ------------------------------------------------------------------ GIPHY

    /**
     * Search GIFs (or stickers when [stickers] is true) via the Worker proxy:
     * GET $STORAGE_BASE/api/giphy/search?q=...&stickers=0|1
     *
     * Failure carries [GiphyNotConfiguredException] when the Worker answers
     * 503 (GIPHY key not configured yet).
     */
    suspend fun giphySearch(query: String, stickers: Boolean): Result<List<GiphyItem>> {
        val q = query.trim()
        if (q.isEmpty()) return giphyTrending(stickers)
        val url = "${ChatMeCloudClient.STORAGE_BASE}/api/giphy/search".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("q", q)
            ?.addQueryParameter("query", q)
            ?.addQueryParameter("stickers", if (stickers) "1" else "0")
            ?.addQueryParameter("type", if (stickers) "stickers" else "gifs")
            ?.addQueryParameter("limit", "30")
            ?.build()?.toString()
            ?: return Result.failure(IOException("GIF search setup pending"))
        return giphyRequest(url)
    }

    /** Trending GIFs/stickers via GET $STORAGE_BASE/api/giphy/trending. */
    suspend fun giphyTrending(stickers: Boolean): Result<List<GiphyItem>> {
        val url = "${ChatMeCloudClient.STORAGE_BASE}/api/giphy/trending".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("stickers", if (stickers) "1" else "0")
            ?.addQueryParameter("type", if (stickers) "stickers" else "gifs")
            ?.addQueryParameter("limit", "30")
            ?.build()?.toString()
            ?: return Result.failure(IOException("GIF search setup pending"))
        return giphyRequest(url)
    }

    private suspend fun giphyRequest(url: String): Result<List<GiphyItem>> =
        withContext(Dispatchers.IO) {
            try {
                val body = authedGet(url, maxBytes = 1024 * 1024)
                    ?: return@withContext Result.failure(
                        IOException("Login expire ho gaya, app dobara kholo")
                    )
                Result.success(parseGiphyItems(body))
            } catch (e: CancellationException) {
                throw e
            } catch (e: GiphyNotConfiguredException) {
                Result.failure(e)
            } catch (e: Exception) {
                Log.e(TAG, "giphy request failed", e)
                Result.failure(
                    if (e is IOException && !e.message.isNullOrBlank()) e
                    else IOException("GIF load nahi hue, dobara try karo")
                )
            }
        }

    /**
     * Accepts both the raw GIPHY shape
     * ({data:[{id,title,images:{fixed_width:{url,width,height},original:{url}}} ]})
     * and a Worker-normalised shape
     * ({results|items|gifs:[{id,title,previewUrl,fullUrl,width,height}]} or a
     * bare JSON array), so either Worker implementation works unchanged.
     */
    private fun parseGiphyItems(body: String): List<GiphyItem> {
        val trimmed = body.trim()
        val array: JSONArray = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> {
                val root = JSONObject(trimmed)
                root.optJSONArray("data")
                    ?: root.optJSONArray("results")
                    ?: root.optJSONArray("items")
                    ?: root.optJSONArray("gifs")
                    ?: root.optJSONArray("stickers")
                    ?: JSONArray()
            }
        }
        val out = ArrayList<GiphyItem>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val parsed = parseGiphyItem(item) ?: continue
            out.add(parsed)
        }
        return out
    }

    private fun parseGiphyItem(item: JSONObject): GiphyItem? {
        val id = item.optString("id").ifBlank { return null }
        val title = item.optString("title").trim()

        // Worker-normalised flat fields first.
        var preview = firstNonBlank(
            item.optString("previewUrl"), item.optString("preview_url"),
            item.optString("preview"), item.optString("thumbUrl"),
            item.optString("thumbnailUrl")
        )
        var full = firstNonBlank(
            item.optString("fullUrl"), item.optString("full_url"),
            item.optString("url"), item.optString("gifUrl"), item.optString("gif_url")
        )
        var width = item.optInt("width", 0)
        var height = item.optInt("height", 0)

        // Raw GIPHY images object.
        val images = item.optJSONObject("images")
        if (images != null) {
            val fixedWidth = images.optJSONObject("fixed_width")
                ?: images.optJSONObject("fixed_height")
                ?: images.optJSONObject("preview_gif")
                ?: images.optJSONObject("downsized")
            val original = images.optJSONObject("original")
                ?: images.optJSONObject("downsized_large")
                ?: fixedWidth
            if (preview.isBlank()) preview = fixedWidth?.optString("url").orEmpty()
            if (full.isBlank()) full = original?.optString("url").orEmpty()
            if (width <= 0) width = parseDim(fixedWidth?.optString("width"))
                .takeIf { it > 0 } ?: parseDim(original?.optString("width"))
            if (height <= 0) height = parseDim(fixedWidth?.optString("height"))
                .takeIf { it > 0 } ?: parseDim(original?.optString("height"))
        }

        if (full.isBlank()) full = preview
        if (preview.isBlank()) preview = full
        if (full.isBlank()) return null
        return GiphyItem(
            id = id,
            title = title,
            previewUrl = preview,
            fullUrl = full,
            width = width,
            height = height
        )
    }

    private fun parseDim(raw: String?): Int = raw?.trim()?.toIntOrNull() ?: 0

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    // ------------------------------------------------------------ Link preview

    private const val LINK_PREVIEW_CACHE_CAP = 100
    private val linkPreviewCache = ConcurrentHashMap<String, LinkPreview>()

    /**
     * GET $STORAGE_BASE/api/link-preview?url=... with auth. Returns null on
     * any failure (preview is best-effort decoration, never blocks a bubble).
     * Successful results are kept in a small in-memory cache.
     */
    suspend fun fetchLinkPreview(url: String): LinkPreview? {
        val target = url.trim()
        if (target.isEmpty()) return null
        linkPreviewCache[target]?.let { return it }
        val requestUrl = "${ChatMeCloudClient.STORAGE_BASE}/api/link-preview".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("url", target)
            ?.build()?.toString()
            ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val body = authedGet(requestUrl, maxBytes = 256 * 1024)
                    ?: return@withContext null
                val preview = parseLinkPreview(target, body) ?: return@withContext null
                if (linkPreviewCache.size >= LINK_PREVIEW_CACHE_CAP) {
                    // Evict a few arbitrary (oldest-inserted-ish) entries.
                    val iterator = linkPreviewCache.keys.iterator()
                    var evicted = 0
                    while (iterator.hasNext() && evicted < 10) {
                        linkPreviewCache.remove(iterator.next())
                        evicted++
                    }
                }
                linkPreviewCache[target] = preview
                preview
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "link preview failed", e)
                null
            }
        }
    }

    private fun parseLinkPreview(requestedUrl: String, body: String): LinkPreview? {
        val root = JSONObject(body.trim())
        // Accept a flat object or one nested under data/preview.
        val obj = root.optJSONObject("data") ?: root.optJSONObject("preview") ?: root
        val title = firstNonBlank(obj.optString("title"), obj.optString("ogTitle"))
        val description = firstNonBlank(
            obj.optString("description"), obj.optString("ogDescription"),
            obj.optString("desc")
        )
        val image = firstNonBlank(
            obj.optString("imageUrl"), obj.optString("image_url"),
            obj.optString("image"), obj.optString("ogImage"),
            obj.optString("thumbnailUrl"), obj.optString("thumbnail")
        ).ifBlank { null }
        val siteName = firstNonBlank(
            obj.optString("siteName"), obj.optString("site_name"),
            obj.optString("site"), obj.optString("provider")
        ).ifBlank { null }
        val finalUrl = firstNonBlank(obj.optString("url"), requestedUrl)
        if (title.isBlank() && description.isBlank() && image == null) return null
        return LinkPreview(
            url = finalUrl,
            title = title.ifBlank { siteName ?: finalUrl },
            description = description,
            imageUrl = image,
            siteName = siteName
        )
    }

    private val urlRegex = Regex(
        """(?i)\b((?:https?://|www\.)[^\s<>"']+)"""
    )

    /** First http(s)/www URL in [text], trailing sentence punctuation trimmed. */
    fun extractFirstUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val match = urlRegex.find(text) ?: return null
        var url = match.groupValues[1]
        // Trim punctuation that belongs to the sentence, not the URL.
        while (url.isNotEmpty() && url.last() in ".,;:!?") url = url.dropLast(1)
        while (url.endsWith(")") && url.count { it == ')' } > url.count { it == '(' }) {
            url = url.dropLast(1)
        }
        while (url.endsWith("]") && url.count { it == ']' } > url.count { it == '[' }) {
            url = url.dropLast(1)
        }
        if (url.isBlank()) return null
        return if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
    }

    /** YouTube video id from watch/shorts/embed/live/youtu.be URLs, else null. */
    fun youtubeId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = try { Uri.parse(url.trim()) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase(Locale.US) ?: return null
        val segments = uri.pathSegments ?: emptyList()
        val candidate: String? = when {
            host == "youtu.be" || host.endsWith(".youtu.be") -> segments.firstOrNull()
            host.contains("youtube.") || host.contains("youtube-nocookie.") -> {
                val v = uri.getQueryParameter("v")
                if (!v.isNullOrBlank()) v
                else if (segments.size >= 2 &&
                    segments[0] in listOf("shorts", "embed", "live", "v", "clip")
                ) segments[1] else null
            }
            else -> null
        }
        val id = candidate?.trim().orEmpty()
        return if (id.matches(Regex("[A-Za-z0-9_-]{6,20}"))) id else null
    }

    // ---------------------------------------------------------------- Location

    /**
     * Wire format for a location message (plain text, so old app versions
     * still show a tappable Maps link):
     * ```
     * 📍 Location            (or 📍 Live location)
     * https://maps.google.com/?q=<lat>,<lng>
     * live_until=<epochMs>   (live only)
     * ```
     */
    fun encodeLocationMessage(lat: Double, lng: Double, liveUntilMs: Long? = null): String {
        val latStr = String.format(Locale.US, "%.6f", lat)
        val lngStr = String.format(Locale.US, "%.6f", lng)
        val header = if (liveUntilMs != null) "📍 Live location" else "📍 Location"
        val base = "$header\nhttps://maps.google.com/?q=$latStr,$lngStr"
        return if (liveUntilMs != null) "$base\nlive_until=$liveUntilMs" else base
    }

    /**
     * Parses [encodeLocationMessage] output, and also any plain text that
     * contains a maps `?q=<lat>,<lng>` link or a `geo:<lat>,<lng>` URI.
     * Returns null when no plausible coordinates are present.
     */
    fun parseLocationMessage(text: String?): SharedLocation? {
        if (text.isNullOrBlank()) return null
        val coordRegex = Regex(
            """(?:[?&]q=|geo:)(-?\d{1,3}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)"""
        )
        val match = coordRegex.find(text) ?: return null
        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lng = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        if (lat == 0.0 && lng == 0.0) return null
        val liveUntil = Regex("""live_until=(\d{10,})""").find(text)
            ?.groupValues?.get(1)?.toLongOrNull()
        return SharedLocation(lat = lat, lng = lng, liveUntilMs = liveUntil)
    }

    /**
     * Current device location via [LocationManager] only (no Play Services
     * dependency). Returns the freshest last-known fix when it is recent,
     * otherwise waits up to ~10s for a single update and falls back to the
     * last-known fix. Returns null when location permission is missing, no
     * provider is enabled, or no fix is available.
     *
     * NOTE for integration: ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION
     * must be declared in AndroidManifest.xml and granted at runtime.
     */
    suspend fun getCurrentLocation(context: Context): Pair<Double, Double>? {
        val appContext = context.applicationContext
        val hasFine = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val manager = appContext.getSystemService(Context.LOCATION_SERVICE)
            as? LocationManager ?: return null

        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).filter { provider ->
            try {
                manager.allProviders.contains(provider) &&
                    (provider == LocationManager.PASSIVE_PROVIDER ||
                        manager.isProviderEnabled(provider))
            } catch (_: Exception) {
                false
            }
        }
        if (providers.isEmpty()) return null

        fun lastKnown(): Location? {
            var best: Location? = null
            for (provider in providers) {
                val loc = try {
                    @Suppress("MissingPermission")
                    manager.getLastKnownLocation(provider)
                } catch (_: SecurityException) {
                    null
                } catch (_: Exception) {
                    null
                }
                if (loc != null && (best == null || loc.time > best.time)) best = loc
            }
            return best
        }

        val cached = lastKnown()
        val freshEnoughMs = 2 * 60 * 1000L
        if (cached != null &&
            System.currentTimeMillis() - cached.time <= freshEnoughMs
        ) {
            return cached.latitude to cached.longitude
        }

        // Ask the enabled active providers for one fresh fix (10s budget).
        val activeProviders = providers.filter { it != LocationManager.PASSIVE_PROVIDER }
        if (activeProviders.isEmpty()) {
            return cached?.let { it.latitude to it.longitude }
        }
        val fresh = withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        // v1.8: unregister on success too — previously
                        // only cancellation removed updates, so GPS
                        // kept running after every fix.
                        try { manager.removeUpdates(this) }
                        catch (_: Exception) {}
                        if (cont.isActive) cont.resume(location)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
                    }

                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                cont.invokeOnCancellation {
                    try { manager.removeUpdates(listener) } catch (_: Exception) {}
                }
                var requested = false
                for (provider in activeProviders) {
                    try {
                        @Suppress("MissingPermission")
                        manager.requestLocationUpdates(
                            provider, 0L, 0f, listener, Looper.getMainLooper()
                        )
                        requested = true
                    } catch (_: SecurityException) {
                        // Permission revoked between check and request.
                    } catch (_: Exception) {
                    }
                }
                if (!requested && cont.isActive) cont.resume(null)
            }
        }
        val result = fresh ?: cached
        return result?.let { it.latitude to it.longitude }
    }

    // ------------------------------------------------------------------- HTTP

    /**
     * Authenticated GET against the Worker. Returns the body on 2xx, null
     * when there is no signed-in user / token. Throws
     * [GiphyNotConfiguredException] on 503 and [IOException] on other
     * non-2xx. Retries once with a force-refreshed token on 401, mirroring
     * [ChatMeCloudClient.signedUrl].
     */
    private suspend fun authedGet(url: String, maxBytes: Int): String? {
        var token = ChatMeCloudClient.getFirebaseToken() ?: return null
        repeat(2) { attempt ->
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .addHeader("Accept", "application/json")
                .get()
                .build()
            val outcome = executeCancellable(httpClient.newCall(request)).use { res ->
                when {
                    res.isSuccessful -> readBodyLimited(res, maxBytes)
                    res.code == 401 && attempt == 0 -> RETRY_401
                    res.code == 503 -> throw GiphyNotConfiguredException()
                    else -> throw IOException("Server error (${res.code}), dobara try karo")
                }
            }
            if (outcome != RETRY_401) return outcome
            ChatMeCloudClient.invalidateCachedToken()
            token = ChatMeCloudClient.getFirebaseToken(forceRefresh = true) ?: return null
        }
        return null
    }

    private const val RETRY_401 = "\u0000RETRY_401"

    private fun readBodyLimited(response: Response, maxBytes: Int): String {
        val body = response.body ?: return ""
        return body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                if (n < 0) break
                out.write(buffer, 0, n)
                total += n
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    /** Cancellation of the coroutine cancels the OkHttp call (audit B4 style). */
    private suspend fun executeCancellable(call: Call): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { try { call.cancel() } catch (_: Exception) {} }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }
}
