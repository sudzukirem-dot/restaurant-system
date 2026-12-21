CREATE TABLE IF NOT EXISTS reservations (
    id           SERIAL PRIMARY KEY,
    visitor_id   INTEGER NOT NULL,
    table_zone   TEXT NOT NULL,
    reserve_time TEXT NOT NULL,
    persons      INTEGER NOT NULL DEFAULT 0,
    confirmed    BOOLEAN NOT NULL DEFAULT FALSE
);
