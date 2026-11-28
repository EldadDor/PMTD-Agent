package dev.pmtd.agent

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TmdbIdentityArgumentsTest {
    @Test
    fun `identity filter rejects invalid and mixed commands before startup`() {
        val batch = "--tmdb-identity-batch=20"
        val invalid = listOf(
            arrayOf("--tmdb-identity-media=tv"),
            arrayOf(batch, "--tmdb-identity-media="),
            arrayOf(batch, "--tmdb-identity-media=TV"),
            arrayOf(batch, "--tmdb-identity-media=series"),
            arrayOf(batch, "--tmdb-identity-media"),
            arrayOf(batch, "--tmdb-identity-media=tv", "--tmdb-identity-media=movie"),
            arrayOf("--tmdb-identity-batch=0", "--tmdb-identity-media=tv"),
            arrayOf("--tmdb-identity-batch=21", "--tmdb-identity-media=tv"),
            arrayOf(batch, "--tmdb-identity-media=tv", "--tmdb-resume-job=00000000-0000-0000-0000-000000000000"),
            arrayOf(batch, "--tmdb-identity-media=tv", "--recommend-from=2030-01-01"),
        )
        for (args in invalid) {
            assertThatThrownBy { main(args) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}
