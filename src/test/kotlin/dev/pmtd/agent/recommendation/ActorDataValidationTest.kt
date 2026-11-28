package dev.pmtd.agent.recommendation

import java.nio.file.Files
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ActorDataValidationTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `preference import accepts exact header and valid integer endpoints`() {
        val file = temp.resolve("synthetic.tsv")
        Files.writeString(file, "tmdb_person_id\tscore\r\n1\t0\r\n2\t5\r\n3\t10\r\n")
        assertThat(parseActorPreferences(file)).containsExactlyEntriesOf(linkedMapOf(1L to 0, 2L to 5, 3L to 10))
        Files.writeString(file, "tmdb_person_id\tscore\n")
        assertThat(parseActorPreferences(file)).isEmpty()
    }

    @Test
    fun `invalid preference input is rejected without including file contents in error`() {
        val file = temp.resolve("synthetic.tsv")
        val invalid = listOf(
            "", "score\ttmdb_person_id\n0\t1\n", "tmdb_person_id\tscore\textra\n1\t5\tx\n",
            "tmdb_person_id\tscore\n0\t5\n", "tmdb_person_id\tscore\n-1\t5\n",
            "tmdb_person_id\tscore\n1\t-1\n", "tmdb_person_id\tscore\n1\t11\n",
            "tmdb_person_id\tscore\n1\t5\n01\t6\n", "tmdb_person_id\tscore\n1\t5\n1\t5\n",
            "tmdb_person_id\tscore\n9223372036854775808\t5\n", "tmdb_person_id\tscore\n1\t2147483648\n",
            "tmdb_person_id\tscore\n1\t5\textra\n", "tmdb_person_id\tscore\n1\tprivate-value\n",
            "tmdb_person_id\tscore\n1\t5\n\n", "tmdb_person_id\tscore\n1\t 5\n",
        )
        for (contents in invalid) {
            Files.writeString(file, contents)
            assertThatThrownBy { parseActorPreferences(file) }.isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageNotContaining("private-value")
        }
    }

    @Test
    fun `role estimates respect boundaries and confirmed override takes precedence`() {
        assertThat(actorRole(0, null)).isEqualTo(ActorRoleImportance.MAJOR to false)
        assertThat(actorRole(2, null)).isEqualTo(ActorRoleImportance.MAJOR to false)
        assertThat(actorRole(3, null)).isEqualTo(ActorRoleImportance.SUPPORTING to false)
        assertThat(actorRole(9, null)).isEqualTo(ActorRoleImportance.SUPPORTING to false)
        assertThat(actorRole(10, null)).isEqualTo(ActorRoleImportance.UNKNOWN to false)
        assertThat(actorRole(null, null)).isEqualTo(ActorRoleImportance.UNKNOWN to false)
        assertThat(actorRole(0, "supporting")).isEqualTo(ActorRoleImportance.SUPPORTING to true)
        assertThat(actorRole(null, "major")).isEqualTo(ActorRoleImportance.MAJOR to true)
        assertThat(actorRole(0, "unknown")).isEqualTo(ActorRoleImportance.UNKNOWN to true)
        assertThatThrownBy { actorRole(1, "invalid") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
