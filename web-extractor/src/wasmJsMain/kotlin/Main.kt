package wx

import com.yushosei.newpipe.extractor.NewPipe
import com.yushosei.newpipe.extractor.ServiceList
import com.yushosei.newpipe.extractor.downloader.Downloader
import com.yushosei.newpipe.extractor.downloader.Request
import com.yushosei.newpipe.extractor.downloader.Response
import com.yushosei.newpipe.extractor.localization.ContentCountry
import com.yushosei.newpipe.extractor.localization.Localization
import com.yushosei.newpipe.extractor.stream.AudioStream
import com.yushosei.newpipe.extractor.stream.DeliveryMethod
import com.yushosei.newpipe.extractor.stream.StreamInfoItem
import com.yushosei.newpipe.util.ExtractorHelper
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlin.js.JsExport
import kotlin.js.js
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Feasibility spike: run NewPipeExtractor-KMP as Kotlin/Wasm in the browser.
 *
 * All extractor traffic is routed through the Node proxy (`/proxy?url=...`), because the
 * browser cannot set the User-Agent (or other forbidden) headers the extractor needs. The
 * desired User-Agent is forwarded in `X-Proxy-User-Agent` for the proxy to apply.
 */

/** Reads window.PROXY_BASE, defaulting to the local Node proxy. */
private fun jsProxyBase(): String = js(
    "((typeof window === 'object' && window && " +
        "typeof window.PROXY_BASE === 'string' && window.PROXY_BASE.length > 0) " +
        "? window.PROXY_BASE : 'http://localhost:8787')"
)

/** Browsers silently drop these; sending them would only cause trouble. */
private val FORBIDDEN_HEADERS = setOf(
    "accept-charset", "accept-encoding", "access-control-request-headers",
    "access-control-request-method", "connection", "content-length", "cookie",
    "cookie2", "date", "dnt", "expect", "host", "keep-alive", "origin", "referer",
    "set-cookie", "te", "trailer", "transfer-encoding", "upgrade", "user-agent", "via",
)

// The extractor expects a YouTube client UA; browsers cannot set User-Agent, so this is
// forwarded to the proxy as X-Proxy-User-Agent.
private const val USER_AGENT =
    "com.google.android.youtube/19.09.37 (Linux; U; Android 11) gzip"

private val httpClient: HttpClient by lazy {
    HttpClient(Js) {
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 30_000
        }
    }
}

/** Ktor-based Downloader that proxies every request through the Node server. */
private class ProxyDownloader(private val client: HttpClient) : Downloader() {
    override suspend fun execute(request: Request): Response {
        val originalUrl = request.url()
        val proxiedUrl = proxyBase().trimEnd('/') + "/proxy?url=" + encodeUriComponent(originalUrl)

        val httpMethod = when (request.httpMethod().uppercase()) {
            "POST" -> HttpMethod.Post
            "HEAD" -> HttpMethod.Head
            "PUT" -> HttpMethod.Put
            "DELETE" -> HttpMethod.Delete
            else -> HttpMethod.Get
        }

        val body = request.dataToSend()?.decodeToString()
        val response = client.request(proxiedUrl) {
            method = httpMethod
            header("X-Proxy-User-Agent", USER_AGENT)
            for ((name, values) in request.headers()) {
                val key = name.lowercase()
                if (key in FORBIDDEN_HEADERS) continue
                for (value in values) header(name, value)
            }
            if (body != null && httpMethod != HttpMethod.Get && httpMethod != HttpMethod.Head) {
                setBody(body)
            }
        }

        val text = try {
            response.bodyAsText()
        } catch (t: Throwable) {
            ""
        }

        return Response(
            response.status.value,
            response.status.description,
            response.headers.entries().associate { it.key to it.value },
            text,
            proxiedUrl,
        )
    }
}

private fun proxyBase(): String = jsProxyBase()

private fun encodeUriComponent(value: String): String {
    val hex = "0123456789ABCDEF"
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        val char = code.toChar()
        val unreserved = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
            char in "-_.!~*'()"
        if (unreserved) {
            out.append(char)
        } else {
            out.append('%').append(hex[code shr 4]).append(hex[code and 0x0F])
        }
    }
    return out.toString()
}

private fun jsonString(value: String): String {
    val out = StringBuilder("\"")
    for (char in value) {
        when (char) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (char < ' ') {
                out.append("\\u").append(char.code.toString(16).padStart(4, '0'))
            } else {
                out.append(char)
            }
        }
    }
    return out.append('"').toString()
}

private fun errorJson(message: String): String =
    "{\"error\":" + jsonString(message.ifBlank { "unknown error" }) + "}"

private fun videoIdOf(url: String): String {
    val fromQuery = url.substringAfter("v=", "").substringBefore('&')
    if (fromQuery.isNotEmpty()) return fromQuery
    val short = url.substringAfter("youtu.be/", "").substringBefore('?').substringBefore('&')
    if (short.isNotEmpty()) return short.substringBefore('/')
    val shorts = url.substringAfter("/shorts/", "").substringBefore('?').substringBefore('&')
    if (shorts.isNotEmpty()) return shorts.substringBefore('/')
    return ""
}

private fun bitrateOf(stream: AudioStream): Int =
    if (stream.averageBitrate > 0) stream.averageBitrate else stream.bitrate

private var initialized = false

private fun ensureInitialized() {
    if (initialized) return
    NewPipe.init(
        ProxyDownloader(httpClient),
        Localization("en", "IN"),
        ContentCountry("IN"),
    )
    initialized = true
}

private val scope = CoroutineScope(Dispatchers.Default)

/**
 * Exported as window.wx.search. Kotlin/Wasm has no suspend-function exports yet, so the
 * result is delivered to a JavaScript callback; the page wraps it in a Promise.
 */
@JsExport
fun search(query: String, onDone: (String) -> Unit) {
    scope.launch { onDone(searchJson(query)) }
}

private suspend fun searchJson(query: String): String {
    return try {
        ensureInitialized()
        val serviceId = ServiceList.YouTube.serviceId
        val info = ExtractorHelper.searchFor(serviceId, query, listOf("music_songs"), "")

        val json = StringBuilder("[")
        var count = 0
        for (item in info.relatedItems) {
            if (item !is StreamInfoItem) continue
            val videoId = videoIdOf(item.url)
            if (videoId.isEmpty()) continue
            if (count > 0) json.append(',')
            json.append("{\"title\":").append(jsonString(item.name))
                .append(",\"artist\":").append(jsonString(item.uploaderName ?: ""))
                .append(",\"videoId\":").append(jsonString(videoId))
                .append('}')
            count++
        }
        json.append(']')

        val errors = info.getErrors()
        if (count == 0 && errors.isNotEmpty()) {
            val first = errors.first()
            errorJson(first.message ?: first.toString())
        } else {
            json.toString()
        }
    } catch (t: Throwable) {
        errorJson(t.message ?: t.toString())
    }
}

/** Exported as window.wx.stream, delivering JSON {url, mimeType, bitrate} to a callback. */
@JsExport
fun stream(id: String, onDone: (String) -> Unit) {
    scope.launch { onDone(streamJson(id)) }
}

private suspend fun streamJson(id: String): String {
    return try {
        ensureInitialized()
        val info = ExtractorHelper.getStreamInfo(
            ServiceList.YouTube.serviceId,
            "https://www.youtube.com/watch?v=" + id,
        )

        val best = info.audioStreams
            .filter { it.content.startsWith("http") }
            .filter { it.deliveryMethod != DeliveryMethod.HLS && it.deliveryMethod != DeliveryMethod.SS }
            .maxByOrNull { bitrateOf(it) }
            ?: return errorJson("no direct audio stream")

        "{\"url\":" + jsonString(best.content) +
            ",\"mimeType\":" + jsonString(best.format?.mimeType ?: "") +
            ",\"bitrate\":" + bitrateOf(best) + "}"
    } catch (t: Throwable) {
        errorJson(t.message ?: t.toString())
    }
}

fun main() {
    ensureInitialized()
}
