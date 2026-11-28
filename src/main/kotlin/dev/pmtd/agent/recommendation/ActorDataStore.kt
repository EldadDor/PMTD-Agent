package dev.pmtd.agent.recommendation

import dev.pmtd.agent.discovery.TmdbCastMember
import dev.pmtd.agent.discovery.TmdbMedia
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

internal fun parseActorPreferences(path: Path): Map<Long, Int> {
    val lines = Files.readAllLines(path, Charsets.UTF_8)
    require(lines.isNotEmpty() && lines.first() == "tmdb_person_id\tscore") { "Invalid preference file header" }
    val result = linkedMapOf<Long, Int>()
    for (line in lines.drop(1)) {
        val fields = line.split('\t')
        require(fields.size == 2 && fields[0].matches(Regex("[0-9]+")) && fields[1].matches(Regex("[0-9]+"))) { "Invalid preference row" }
        val id = fields[0].toLongOrNull()
        val score = fields[1].toIntOrNull()
        require(id != null && id > 0 && score != null && score in 0..10 && result.putIfAbsent(id, score) == null) { "Invalid or duplicate preference" }
    }
    return result
}

internal data class ActorRoleEvidence(val personId: Long, val score: Int, val role: ActorRoleImportance, val overridden: Boolean)
internal data class ActorCastEvidence(val fresh: Boolean, val actors: List<ActorRoleEvidence>)
internal fun actorRole(order: Int?, override: String?): Pair<ActorRoleImportance, Boolean> =
    if (override != null) ActorRoleImportance.valueOf(override.uppercase()) to true else when (order) {
        in 0..2 -> ActorRoleImportance.MAJOR to false
        in 3..9 -> ActorRoleImportance.SUPPORTING to false
        else -> ActorRoleImportance.UNKNOWN to false
    }

@Service
@Profile("postgres")
internal class ActorDataStore(private val jdbc: JdbcClient, private val tx: TransactionTemplate) {
    fun importPreferences(items: Map<Long, Int>) = tx.executeWithoutResult {
        for ((id, score) in items) jdbc.sql("""INSERT INTO actor_preference(tmdb_person_id,score,updated_at) VALUES (:id,:score,:now)
            ON CONFLICT(tmdb_person_id) DO UPDATE SET score=EXCLUDED.score,updated_at=EXCLUDED.updated_at""")
            .param("id", id).param("score", score).param("now", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)).update()
    }
    fun removePreference(id: Long) { require(id > 0); jdbc.sql("DELETE FROM actor_preference WHERE tmdb_person_id=:id").param("id", id).update() }
    fun setRole(media: String, title: Long, person: Long, role: String?) {
        require(media in setOf("movie", "tv") && title > 0 && person > 0 && (role == null || role in setOf("major", "supporting", "unknown")))
        if (role == null) jdbc.sql("DELETE FROM actor_role_override WHERE media_type=:media AND tmdb_id=:title AND tmdb_person_id=:person")
            .param("media",media).param("title",title).param("person",person).update()
        else jdbc.sql("""INSERT INTO actor_role_override(media_type,tmdb_id,tmdb_person_id,role_importance,updated_at)
            VALUES (:media,:title,:person,:role,:now) ON CONFLICT(media_type,tmdb_id,tmdb_person_id)
            DO UPDATE SET role_importance=EXCLUDED.role_importance,updated_at=EXCLUDED.updated_at""")
            .param("media",media).param("title",title).param("person",person).param("role",role)
            .param("now",java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)).update()
    }
    fun creditWork(from: java.time.LocalDate, to: java.time.LocalDate, limit: Int, now: Instant): List<Pair<TmdbMedia, Long>> = jdbc.sql("""
        SELECT c.media_type,c.tmdb_id FROM tmdb_candidate c LEFT JOIN tmdb_cast_snapshot s USING(media_type,tmdb_id)
        WHERE c.primary_date BETWEEN :from AND :to AND (s.fetched_at IS NULL OR s.fetched_at < :cutoff)
        ORDER BY CASE WHEN s.fetched_at IS NULL THEN 0 ELSE 1 END,c.primary_date,c.media_type,c.tmdb_id LIMIT :lim
        """).param("from",from).param("to",to).param("cutoff",now.minus(7,ChronoUnit.DAYS).atOffset(java.time.ZoneOffset.UTC)).param("lim",limit)
        .query { r,_ -> TmdbMedia.entries.single { it.resource == r.getString("media_type") } to r.getLong("tmdb_id") }.list()
    fun saveCast(media: TmdbMedia, id: Long, members: List<TmdbCastMember>, now: Instant) = tx.executeWithoutResult {
        require(members.size <= 500 && members.map { it.personId }.distinct().size == members.size && members.all { it.personId > 0 && (it.billingOrder == null || it.billingOrder >= 0) })
        jdbc.sql("SELECT pg_advisory_xact_lock(1347245126, 1)").query { _,_ -> true }.single()
        jdbc.sql("""INSERT INTO tmdb_cast_snapshot(media_type,tmdb_id,fetched_at,source_endpoint,cast_count)
            VALUES(:media,:id,:now,:source,:count) ON CONFLICT(media_type,tmdb_id) DO UPDATE SET
            fetched_at=EXCLUDED.fetched_at,source_endpoint=EXCLUDED.source_endpoint,cast_count=EXCLUDED.cast_count""")
            .param("media",media.resource).param("id",id).param("now",now.atOffset(java.time.ZoneOffset.UTC))
            .param("source",if (media == TmdbMedia.MOVIE) "movie_credits" else "tv_aggregate_credits").param("count",members.size).update()
        jdbc.sql("DELETE FROM tmdb_cast_member WHERE media_type=:media AND tmdb_id=:id").param("media",media.resource).param("id",id).update()
        for (member in members) jdbc.sql("INSERT INTO tmdb_cast_member(media_type,tmdb_id,tmdb_person_id,billing_order) VALUES(:media,:id,:person,:billing)")
            .param("media",media.resource).param("id",id).param("person",member.personId).param("billing",member.billingOrder,java.sql.Types.INTEGER).update()
    }
    // Invoked inside the caller's repeatable-read transaction.
    fun evidence(now: Instant): Map<Pair<String, Long>, ActorCastEvidence> {
        val snapshots = jdbc.sql("""SELECT s.media_type,s.tmdb_id,s.fetched_at,s.cast_count,COUNT(m.tmdb_person_id) AS actual_count
            FROM tmdb_cast_snapshot s LEFT JOIN tmdb_cast_member m USING(media_type,tmdb_id)
            GROUP BY s.media_type,s.tmdb_id,s.fetched_at,s.cast_count""").query { r,_ ->
            (r.getString("media_type") to r.getLong("tmdb_id")) to
                (r.getObject("fetched_at", java.time.OffsetDateTime::class.java).toInstant() to (r.getLong("actual_count") == r.getLong("cast_count")))
        }.list().toMap()
        val actors = jdbc.sql("""SELECT m.media_type,m.tmdb_id,m.tmdb_person_id,m.billing_order,p.score,o.role_importance
            FROM tmdb_cast_member m JOIN actor_preference p USING(tmdb_person_id)
            LEFT JOIN actor_role_override o USING(media_type,tmdb_id,tmdb_person_id)""").query { r,_ ->
            val (role, overridden) = actorRole(r.getObject("billing_order", Integer::class.java)?.toInt(),r.getString("role_importance"))
            (r.getString("media_type") to r.getLong("tmdb_id")) to ActorRoleEvidence(r.getLong("tmdb_person_id"),r.getInt("score"),role,overridden)
        }.list().groupBy({it.first},{it.second})
        return snapshots.mapValues { (key, snapshot) ->
            val (time, complete) = snapshot
            val fresh = complete && !time.isAfter(now) && !time.isBefore(now.minus(7,ChronoUnit.DAYS))
            ActorCastEvidence(fresh, if (fresh) actors[key].orEmpty() else emptyList())
        }
    }
}
