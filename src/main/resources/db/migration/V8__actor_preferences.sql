CREATE TABLE actor_preference (
    tmdb_person_id bigint PRIMARY KEY CHECK (tmdb_person_id > 0),
    score smallint NOT NULL CHECK (score BETWEEN 0 AND 10),
    updated_at timestamptz NOT NULL
);

CREATE TABLE tmdb_cast_snapshot (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    fetched_at timestamptz NOT NULL,
    source_endpoint text NOT NULL CHECK (source_endpoint IN ('movie_credits', 'tv_aggregate_credits')),
    cast_count integer NOT NULL CHECK (cast_count BETWEEN 0 AND 500),
    PRIMARY KEY (media_type, tmdb_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id),
    CHECK ((media_type = 'movie' AND source_endpoint = 'movie_credits') OR
           (media_type = 'tv' AND source_endpoint = 'tv_aggregate_credits'))
);

CREATE TABLE tmdb_cast_member (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    tmdb_person_id bigint NOT NULL CHECK (tmdb_person_id > 0),
    billing_order integer CHECK (billing_order >= 0),
    PRIMARY KEY (media_type, tmdb_id, tmdb_person_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_cast_snapshot(media_type, tmdb_id) ON DELETE CASCADE
);
CREATE INDEX tmdb_cast_person_idx ON tmdb_cast_member(tmdb_person_id);

CREATE TABLE actor_role_override (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    tmdb_person_id bigint NOT NULL CHECK (tmdb_person_id > 0),
    role_importance text NOT NULL CHECK (role_importance IN ('major', 'supporting', 'unknown')),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (media_type, tmdb_id, tmdb_person_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id)
);
