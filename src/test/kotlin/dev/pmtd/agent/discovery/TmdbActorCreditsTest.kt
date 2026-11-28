package dev.pmtd.agent.discovery

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class TmdbActorCreditsTest {
    private val builder = RestClient.builder().baseUrl("https://api.themoviedb.org")
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val source = TmdbDiscovery("synthetic-token", builder.build(), pause = {})

    private fun response(path: String, json: String) {
        server.expect(requestTo("https://api.themoviedb.org$path"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer synthetic-token"))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON))
    }

    @Test
    fun `movie and TV use different endpoints and retain duplicate billing positions`() {
        response("/3/movie/42/credits", """{"id":42,"cast":[{"id":10,"order":0},{"id":11,"order":0},{"id":12}]}""")
        response("/3/tv/42/aggregate_credits", """{"id":42,"cast":[]}""")
        assertThat(source.cast(TmdbMedia.MOVIE, 42)).containsExactly(TmdbCastMember(10, 0), TmdbCastMember(11, 0), TmdbCastMember(12, null))
        assertThat(source.cast(TmdbMedia.TV, 42)).isEmpty()
        server.verify()
    }

    @Test
    fun `credits reject malformed identity cast and billing metadata`() {
        val invalid = listOf(
            """{"id":43,"cast":[]}""",
            """{"id":42}""",
            """{"id":42,"cast":null}""",
            """{"id":42,"cast":[{"id":0}]}""",
            """{"id":42,"cast":[{"id":10},{"id":10}]}""",
            """{"id":42,"cast":[{"id":10,"order":-1}]}""",
            """{"id":42,"cast":[{"id":10,"order":1.5}]}""",
            """{"id":42,"cast":[{"id":10,"order":2147483648}]}""",
            """{"id":42,"cast":[null]}""",
            """{"id":42,"cast":[${(1..501).joinToString { "{\"id\":$it}" }}]}""",
        )
        invalid.forEach { response("/3/movie/42/credits", it) }
        invalid.forEach { _ -> assertThatThrownBy { source.cast(TmdbMedia.MOVIE, 42) }.isInstanceOf(IllegalArgumentException::class.java) }
        server.verify()
    }

    @Test
    fun `credits stop at request budget across retry and hide private request details`() {
        val limited = TmdbDiscovery("synthetic-token", builder.build(), requestLimit = 1, pause = {})
        server.expect(requestTo("https://api.themoviedb.org/3/tv/42/aggregate_credits"))
            .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS))
        assertThatThrownBy { limited.cast(TmdbMedia.TV, 42) }
            .hasMessageContaining("budget").hasMessageNotContaining("synthetic-token").hasMessageNotContaining("42")
        server.verify()
    }

    @Test
    fun `person search returns distinct ambiguous names for explicit selection`() {
        response("/3/search/person?query=Alex&include_adult=false&page=1", """{"results":[{"id":1,"name":"Alex Example","known_for":[{"title":"Synthetic film"}]},{"id":2,"name":"Alex Example","known_for":[{"name":"Synthetic series"}]}]}""")
        assertThat(source.searchPerson("Alex")).containsExactly(
            TmdbPersonMatch(1, "Alex Example", listOf("Synthetic film")),
            TmdbPersonMatch(2, "Alex Example", listOf("Synthetic series")),
        )
        server.verify()
    }
}
