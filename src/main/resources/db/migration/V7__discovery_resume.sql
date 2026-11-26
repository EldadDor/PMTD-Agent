CREATE TABLE discovery_job (
    id uuid PRIMARY KEY,
    date_from date NOT NULL,
    date_to date NOT NULL,
    query_version text NOT NULL CHECK (query_version = 'tmdb-en-v1'),
    created_at timestamptz NOT NULL,
    CHECK (date_from <= date_to AND date_to - date_from <= 30)
);

CREATE TABLE discovery_unit (
    id uuid PRIMARY KEY,
    job_id uuid NOT NULL REFERENCES discovery_job(id),
    media_type text NOT NULL CHECK (media_type IN ('movie', 'tv')),
    date_from date NOT NULL,
    date_to date NOT NULL,
    parent_id uuid REFERENCES discovery_unit(id),
    state text NOT NULL CHECK (state IN ('pending', 'split', 'complete', 'failed', 'capped')),
    last_attempt_at timestamptz,
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'budget', 'persistence')),
    UNIQUE (job_id, media_type, date_from, date_to),
    CHECK (date_from <= date_to AND date_to - date_from <= 30),
    CHECK (parent_id IS NULL OR parent_id <> id),
    CHECK (state <> 'capped' OR date_from = date_to),
    CHECK (state <> 'split' OR date_from < date_to)
);
CREATE INDEX discovery_unit_work_idx ON discovery_unit(job_id, state, media_type, date_from, date_to);

CREATE TABLE discovery_attempt (
    id uuid PRIMARY KEY,
    unit_id uuid NOT NULL REFERENCES discovery_unit(id),
    started_at timestamptz NOT NULL,
    completed_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('complete', 'split', 'capped', 'failed')),
    pages integer CHECK (pages BETWEEN 0 AND 2),
    candidate_count integer CHECK (candidate_count >= 0),
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'budget', 'persistence')),
    CHECK (completed_at >= started_at),
    CHECK ((outcome = 'failed') = (error_category IS NOT NULL))
);
CREATE INDEX discovery_attempt_unit_idx ON discovery_attempt(unit_id, completed_at);

CREATE TABLE tmdb_identity_work (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    state text NOT NULL CHECK (state IN ('pending', 'done', 'failed')),
    last_attempt_at timestamptz,
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    PRIMARY KEY (media_type, tmdb_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id)
);
CREATE INDEX tmdb_identity_work_order_idx ON tmdb_identity_work(state, last_attempt_at, media_type, tmdb_id);
INSERT INTO tmdb_identity_work (media_type, tmdb_id, state)
SELECT media_type, tmdb_id, 'pending' FROM tmdb_candidate WHERE link_status = 'not_checked';

CREATE TABLE tvmaze_schedule_attempt (
    id uuid PRIMARY KEY,
    country char(2) NOT NULL CHECK (country ~ '^[A-Z]{2}$'),
    schedule_date date NOT NULL,
    started_at timestamptz NOT NULL,
    completed_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('complete', 'failed')),
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'persistence')),
    CHECK (completed_at >= started_at),
    CHECK ((outcome = 'failed') = (error_category IS NOT NULL))
);
CREATE INDEX tvmaze_attempt_scope_idx ON tvmaze_schedule_attempt(country, schedule_date, completed_at DESC);
