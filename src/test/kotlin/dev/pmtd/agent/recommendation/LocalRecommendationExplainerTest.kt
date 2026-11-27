package dev.pmtd.agent.recommendation

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class LocalRecommendationExplainerTest {
    private fun item(genres: List<Long> = listOf(18)) = ScoredRecommendation(
        RecommendationCandidate("movie", 987654321, "PRIVATE_SYNTHETIC_TITLE", LocalDate.parse("2030-01-01"),
            "en", listOf(18, 28), listOf("US"), "tt987654321"), 500_000, genres,
    )
    private val fallback = "Shares supported genres with highly rated history."

    @Test
    fun `valid evidence ids use app wording and preserve review caveat`() {
        var evidence: Map<String, String>? = null
        val explainer = LocalRecommendationExplainer { facts ->
            evidence = facts
            """{"evidenceIds":["g1"]}"""
        }
        val output = explainer.explain(item(), "Audience evidence is sparse.")
        assertThat(output).contains("Matches supported genres: Drama.", "Audience evidence is sparse.")
            .doesNotContain("IGNORE THIS MODEL PROSE")
        assertThat(evidence).containsKey("g1").containsKey("review")
        assertThat(evidence.toString()).doesNotContain("PRIVATE_SYNTHETIC_TITLE", "tt987654321", "987654321")
    }

    @Test
    fun `malformed duplicate unknown and oversized selections fall back`() {
        val invalid = listOf(
            "not json", "{}", """{"evidenceIds":[]}""", """{"evidenceIds":["unknown"]}""",
            """{"evidenceIds":["g1","g1"]}""", """{"evidenceIds":["g1","g2","g3"]}""",
            """{"evidenceIds":[42]}""", """{"evidenceIds":["g1"],"explanation":"untrusted prose"}""",
            "x".repeat(100_000),
        )
        for (response in invalid) {
            val explainer = LocalRecommendationExplainer { response }
            assertThat(explainer.explain(item(), null)).isEqualTo(fallback)
        }
    }

    @Test
    fun `transport failure trips circuit and caps first three displayed entries`() {
        var calls = 0
        val failing = LocalRecommendationExplainer { calls++; throw IllegalStateException("synthetic private failure") }
        repeat(4) { assertThat(failing.explain(item(), null)).isEqualTo(fallback) }
        assertThat(calls).isEqualTo(1)

        calls = 0
        val limited = LocalRecommendationExplainer { calls++; """{"evidenceIds":["g1"]}""" }
        assertThat(limited.explain(item(emptyList()), null)).contains("insufficient evidence")
        repeat(3) { limited.explain(item(), null) }
        assertThat(calls).isEqualTo(2)
    }

    @Test
    fun `review alone cannot produce a personalized genre explanation`() {
        val explainer = LocalRecommendationExplainer { """{"evidenceIds":["review"]}""" }
        assertThat(explainer.explain(item(), "Audience evidence is sparse.")).contains("Audience evidence is sparse.")
            .doesNotContain("Matches supported genres:")
    }

    @Test
    fun `selector can choose a different supported genre than the first deterministic fact`() {
        val explainer = LocalRecommendationExplainer { """{"evidenceIds":["g2"]}""" }
        assertThat(explainer.explain(item(listOf(18, 28)), null))
            .isEqualTo("Matches supported genres: Action.")
    }

    @Test
    fun `public and nonlocal origins are rejected without making requests`() {
        for (origin in listOf("http://8.8.8.8:11434", "http://example.com:11434", "https://127.0.0.1:11434")) {
            assertThatThrownBy { LocalRecommendationExplainer.create(origin) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `Spring AI request is bounded and sends evidence only to local fake Ollama`() {
        var capturedPath: String? = null
        var capturedBody: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/chat") { exchange ->
            capturedPath = exchange.requestURI.path
            capturedBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val response = """{"message":{"role":"assistant","content":"{\"evidenceIds\":[\"g1\"]}"},"done":true}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val result = LocalRecommendationExplainer.create("http://127.0.0.1:${server.address.port}").explain(item(), null)
            assertThat(result).isEqualTo("Matches supported genres: Drama.")
            assertThat(capturedPath).isEqualTo("/api/chat")
            val body = checkNotNull(capturedBody)
            val json = JsonMapper.builder().build().readTree(body)
            assertThat(json.path("model").asText()).isEqualTo("SparkLLM/Spark-X2.6-4B:latest")
            assertThat(json.path("think").isBoolean).isTrue()
            assertThat(json.path("think").asBoolean()).isFalse()
            assertThat(json.path("options").path("num_predict").asInt()).isEqualTo(256)
            assertThat(json.path("options").path("temperature").asDouble()).isEqualTo(0.0)
            assertThat(body).contains("g1").doesNotContain("PRIVATE_SYNTHETIC_TITLE", "tt987654321", "987654321")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `Ollama redirect falls back without following destination`() {
        var redirected = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/chat") { exchange ->
            exchange.responseHeaders.add("Location", "/trap")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/trap") { exchange ->
            redirected = true
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        try {
            assertThat(LocalRecommendationExplainer.create("http://127.0.0.1:${server.address.port}").explain(item(), null))
                .isEqualTo(fallback)
            assertThat(redirected).isFalse()
        } finally {
            server.stop(0)
        }
    }
}
