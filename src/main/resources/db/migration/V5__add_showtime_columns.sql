ALTER TABLE events
  ADD COLUMN tmdb_id BIGINT,
  ADD COLUMN release_date VARCHAR(20);
