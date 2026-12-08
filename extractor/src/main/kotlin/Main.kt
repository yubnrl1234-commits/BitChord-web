import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.callloging.CallLogging
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URI
import java.util.concurrent.TimeUnit
import org.schabi.newpipe.extractor.downloader.Response as NewPipeResponse

private const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

private const val MAX_RESULTS = 20

/**
 * NewPipe downloader backed by OkHttp, following the implementation used by the NewPipe app:
 * it executes GET/POST/HEAD requests, forwards the requested headers and body, and returns the
 * status, headers and body in NewPipe's [NewPipeResponse].
 */
class OkHttpDownloader : Downloader() {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override fun execute(request: Request): NewPipeResponse {
        val method = request.httpMethod().uppercase()
        val builder = okhttp3.Request.Builder().url(request.url())

        // Defaults; anything the request carries overrides them below.
        builder.header("User-Agent", USER_AGENT)
        builder.header("Accept-Charset", "UTF-8")
        request.localization()?.let { localization ->
            val language = if (localization.countryCode.isEmpty()) {
                localization.languageCode
            } else {
                "${localization.localizationCode}, ${localization.languageCode};q=0.9"
            }
            builder.header("Accept-Language", language)
        }

        for ((name, values) in request.headers()) {
            builder.removeHeader(name)
            for (value in values) builder.addHeader(name, value)
        }

        val data = request.dataToSend()
        val body = when {
            method == "GET" || method == "HEAD" -> null
            data != null -> data.toRequestBody("application/json".toMediaTypeOrNull())
            else -> ByteArray(0).toRequestBody(null)
        }
        builder.method(method, body)

        client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("reCaptcha challenge requested", request.url())
            }

            val headers = LinkedHashMap<String, List<String>>()
            for (name in response.headers.names()) {
                headers[name] = response.headers.values(name)
            }

            return NewPipeResponse(
                response.code,
                response.message,
                headers,
                response.body?.string() ?: "",
                response.request.url.toString()
            )
        }
    }
}

private fun jsonEscape(value: String): String {
    val out = StringBuilder(value.length + 16)
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch < ' ') out.append(String.format("\\u%04x", ch.code)) else out.append(ch)
        }
    }
    return out.toString()
}

private fun errorJson(message: String): String = """{"error":"${jsonEscape(message)}"}"""

private fun videoIdFromUrl(url: String): String? {
    val uri = try {
        URI(url)
    } catch (e: Exception) {
        return null
    }

    uri.rawQuery
        ?.split('&')
        ?.map { it.split('=', limit = 2) }
        ?.firstOrNull { it.size == 2 && it[0] == "v" }
        ?.let { return it[1] }

    val host = uri.host ?: return null
    if (host.endsWith("youtu.be")) {
        return uri.path?.trimStart('/')?.takeIf { it.isNotEmpty() }
    }

    return null
}

private fun bitrateOf(stream: AudioStream): Int =
    if (stream.averageBitrate > 0) stream.averageBitrate else stream.bitrate

fun main() {
    NewPipe.init(OkHttpDownloader(), Localization("en", "IN"), ContentCountry("IN"))

    val port = System.getenv("PORT")?.toIntOrNull() ?: 8788
    embeddedServer(Netty, port = port, host = "0.0.0.0") { module() }.start(wait = true)
}

fun Application.module() {
    install(CallLogging)
    install(CORS) {
        anyHost()
        allowMethod(HttpMethod.Get)
        allowMethod(HttpMethod.Options)
        allowHeader(io.ktor.http.HttpHeaders.ContentType)
    }

    routing {
        get("/health") {
            call.respondText("ok")
        }

        get("/search") {
            val query = call.request.queryParameters["q"]
            if (query.isNullOrBlank()) {
                call.respondText(
                    errorJson("Missing q query parameter"),
                    ContentType.Application.Json,
                    HttpStatusCode.BadRequest
                )
                return@get
            }

            try {
                val linkHandler = ServiceList.YouTube.searchQHFactory.fromQuery(
                    query,
                    listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
                    ""
                )
                val extractor = ServiceList.YouTube.getSearchExtractor(linkHandler)
                extractor.fetchPage()

                val results = extractor.initialPage.items
                    .asSequence()
                    .mapNotNull { item ->
                        val streamItem = item as? StreamInfoItem ?: return@mapNotNull null
                        val id = videoIdFromUrl(streamItem.url ?: return@mapNotNull null)
                            ?: return@mapNotNull null
                        """{"title":"${jsonEscape(streamItem.name ?: "")}",""" +
                            """"artist":"${jsonEscape(streamItem.uploaderName ?: "")}",""" +
                            """"videoId":"${jsonEscape(id)}",""" +
                            """"durationSeconds":${streamItem.duration}}"""
                    }
                    .take(MAX_RESULTS)
                    .toList()

                call.respondText(
                    results.joinToString(prefix = "[", postfix = "]", separator = ","),
                    ContentType.Application.Json
                )
            } catch (e: Exception) {
                call.respondText(
                    errorJson(e.message ?: e.toString()),
                    ContentType.Application.Json,
                    HttpStatusCode.InternalServerError
                )
            }
        }

        get("/stream") {
            val id = call.request.queryParameters["id"]
            if (id.isNullOrBlank()) {
                call.respondText(
                    errorJson("Missing id query parameter"),
                    ContentType.Application.Json,
                    HttpStatusCode.BadRequest
                )
                return@get
            }

            try {
                val info = StreamInfo.getInfo(
                    ServiceList.YouTube,
                    "https://www.youtube.com/watch?v=$id"
                )

                val best = info.audioStreams
                    .asSequence()
                    .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                    .filter { !it.content.isNullOrBlank() }
                    .maxByOrNull { bitrateOf(it) }

                if (best == null) {
                    call.respondText(
                        errorJson("No direct audio stream available for this video"),
                        ContentType.Application.Json,
                        HttpStatusCode.NotFound
                    )
                    return@get
                }

                val mimeType = best.format?.mimeType ?: "audio/mp4"
                val body = """{"url":"${jsonEscape(best.content)}",""" +
                    """"mimeType":"${jsonEscape(mimeType)}",""" +
                    """"bitrate":${bitrateOf(best)}}"""
                call.respondText(body, ContentType.Application.Json)
            } catch (e: Exception) {
                call.respondText(
                    errorJson(e.message ?: e.toString()),
                    ContentType.Application.Json,
                    HttpStatusCode.InternalServerError
                )
            }
        }
    }
}
