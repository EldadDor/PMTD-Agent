package dev.pmtd.agent.recommendation

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.time.Duration
import org.springframework.ai.ollama.api.OllamaApi
import org.springframework.ai.ollama.api.OllamaApi.ChatRequest
import org.springframework.ai.ollama.api.OllamaApi.Message
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper

internal const val DEFAULT_RECOMMENDATION_REASON = "Shares supported genres with highly rated history."

internal class LocalRecommendationExplainer(private val select: (Map<String, String>) -> String?) {
    private var remaining = 3
    private var unavailable = false

    fun explain(item: ScoredRecommendation, reviewReason: String?): String {
        if (remaining == 0) return DEFAULT_RECOMMENDATION_REASON
        remaining--
        val fallback = withReview(DEFAULT_RECOMMENDATION_REASON, reviewReason)
        if (unavailable) return fallback
        val genres = item.supportedGenres.distinct().sorted().mapNotNull(genreNames::get)
        if (genres.isEmpty()) {
            return withReview("There is insufficient evidence for a personalized explanation.", reviewReason)
        }
        val genreEvidence = genres.mapIndexed { index, name -> "g${index + 1}" to name }.toMap()
        val evidence = genreEvidence.mapValues { (_, name) -> "$name is a supported genre." }.toMutableMap()
        if (!reviewReason.isNullOrBlank()) evidence["review"] = reviewReason
        val answer = try {
            select(evidence)
        } catch (_: Exception) {
            unavailable = true
            return fallback
        }
        val ids = validIds(answer, evidence.keys) ?: return fallback
        val names = ids.mapNotNull(genreEvidence::get)
        if (names.isEmpty()) return fallback
        return withReview("Matches supported genres: ${names.joinToString(", ")}.", reviewReason)
    }

    private fun withReview(reason: String, reviewReason: String?): String =
        if (reviewReason.isNullOrBlank()) reason else "$reason $reviewReason"

    private fun validIds(answer: String?, allowed: Set<String>): List<String>? {
        if (answer.isNullOrBlank() || answer.length > 2048) return null
        val root = try { mapper.readTree(answer) } catch (_: tools.jackson.core.JacksonException) { return null }
        if (!root.isObject || root.size() != 1) return null
        val entries = root.path("evidenceIds")
        if (!entries.isArray || entries.size() !in 1..2) return null
        val ids = mutableListOf<String>()
        for (entry in entries) {
            if (!entry.isString) return null
            ids += entry.stringValue() ?: return null
        }
        return ids.takeIf { it.distinct().size == it.size && allowed.containsAll(it) }
    }

    companion object {
        private val mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build()

        // English display labels for a fixed subset of TMDB movie and TV genres.
        private val genreNames = mapOf(
            12L to "Adventure", 14L to "Fantasy", 16L to "Animation", 18L to "Drama",
            27L to "Horror", 28L to "Action", 35L to "Comedy", 36L to "History",
            37L to "Western", 53L to "Thriller", 80L to "Crime", 99L to "Documentary",
            878L to "Science Fiction", 9648L to "Mystery", 10749L to "Romance",
            10759L to "Action & Adventure", 10764L to "Reality", 10765L to "Sci-Fi & Fantasy",
        )
        private const val model = "SparkLLM/Spark-X2.6-4B:latest"
        private const val responseLimit = 64 * 1024
        private const val prompt = "Select one or two evidence IDs that best explain the genre fit. " +
            "Include at least one genre ID. Return only a JSON object with an evidenceIds array. " +
            "Use only supplied IDs."

        fun create(baseUrl: String): LocalRecommendationExplainer {
            val origin = localOrigin(baseUrl)
            val factory = object : SimpleClientHttpRequestFactory() {
                override fun prepareConnection(connection: HttpURLConnection, httpMethod: String) {
                    super.prepareConnection(connection, httpMethod)
                    connection.instanceFollowRedirects = false
                }
            }
            factory.setProxy(Proxy.NO_PROXY)
            factory.setConnectTimeout(Duration.ofSeconds(2))
            factory.setReadTimeout(Duration.ofSeconds(12))
            val client = RestClient.builder().requestFactory(factory).requestInterceptor { request, body, execution ->
                val response = execution.execute(request, body)
                try {
                    if (!response.statusCode.is2xxSuccessful) throw IOException("Ollama request failed")
                    val bytes = response.body.readNBytes(responseLimit + 1)
                    if (bytes.size > responseLimit) throw IOException("Ollama response limit exceeded")
                    object : ClientHttpResponse by response {
                        override fun getBody() = ByteArrayInputStream(bytes)
                    }
                } catch (e: Exception) {
                    response.close()
                    throw e
                }
            }
            val api = OllamaApi.builder().baseUrl(origin).restClientBuilder(client).build()
            return LocalRecommendationExplainer { evidence ->
                val request = ChatRequest.Builder(model).messages(listOf(
                    Message.builder(Message.Role.SYSTEM).content(prompt).build(),
                    Message.builder(Message.Role.USER).content(mapper.writeValueAsString(evidence)).build(),
                )).stream(false).disableThinking().format("json")
                    .options(mapOf("temperature" to 0.0, "num_predict" to 256)).build()
                val response = api.chat(request)
                val message = response.message()
                if (response.done() == true && response.doneReason() != "length" && message?.toolCalls().isNullOrEmpty()) {
                    message?.content()
                } else null
            }
        }

        private fun localOrigin(value: String): String {
            val uri = try { URI(value) } catch (_: java.net.URISyntaxException) {
                throw IllegalArgumentException("Use a local Ollama HTTP origin")
            }
            val host = if (uri.host == "localhost") "127.0.0.1" else uri.host.orEmpty()
            val octets = host.split('.').mapNotNull { it.toIntOrNull() }
            val local = octets.size == 4 && octets.all { it in 0..255 } && host == octets.joinToString(".") &&
                (octets[0] in setOf(10, 127) || octets[0] == 172 && octets[1] in 16..31 ||
                    octets[0] == 192 && octets[1] == 168)
            require(uri.scheme == "http" && local && uri.rawUserInfo == null &&
                uri.rawPath in listOf("", "/") && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port in 1..65535)) { "Use a loopback or private IPv4 Ollama HTTP origin" }
            val port = if (uri.port == -1) 11434 else uri.port
            return "http://$host:$port"
        }
    }
}
