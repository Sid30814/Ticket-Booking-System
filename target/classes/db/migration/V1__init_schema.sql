-- ============================================================
-- V1: Initial schema - Users, Events, Seats, Bookings
-- ============================================================

CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- Users table
CREATE TABLE users (
    id          UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    username    VARCHAR(50)  NOT NULL UNIQUE,
    email       VARCHAR(150) NOT NULL UNIQUE,
    password    VARCHAR(255) NOT NULL,
    role        VARCHAR(20)  NOT NULL DEFAULT 'USER',
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- Events table
CREATE TABLE events (
    id              UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    name            VARCHAR(200) NOT NULL,
    description     TEXT,
    venue           VARCHAR(300) NOT NULL,
    event_date      TIMESTAMPTZ  NOT NULL,
    total_seats     INT          NOT NULL CHECK (total_seats > 0),
    available_seats INT          NOT NULL CHECK (available_seats >= 0),
    price           NUMERIC(10,2) NOT NULL CHECK (price >= 0),
    status          VARCHAR(30)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_available_lte_total CHECK (available_seats <= total_seats)
);

-- Seats table
CREATE TABLE seats (
    id          UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    event_id    UUID         NOT NULL REFERENCES events(id) ON DELETE CASCADE,
    seat_number VARCHAR(20)  NOT NULL,
    section     VARCHAR(50),
    seat_type   VARCHAR(30)  NOT NULL DEFAULT 'STANDARD',
    status      VARCHAR(30)  NOT NULL DEFAULT 'AVAILABLE',
    version     BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (event_id, seat_number)
);

-- Bookings table
CREATE TABLE bookings (
    id              UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    user_id         UUID         NOT NULL REFERENCES users(id),
    event_id        UUID         NOT NULL REFERENCES events(id),
    status          VARCHAR(30)  NOT NULL DEFAULT 'PENDING',
    total_amount    NUMERIC(10,2) NOT NULL,
    payment_ref     VARCHAR(100),
    expires_at      TIMESTAMPTZ,
    confirmed_at    TIMESTAMPTZ,
    cancelled_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- Booking seats join table
CREATE TABLE booking_seats (
    booking_id  UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    seat_id     UUID NOT NULL REFERENCES seats(id),
    PRIMARY KEY (booking_id, seat_id)
);

-- Indexes for high-throughput queries
CREATE INDEX idx_seats_event_status   ON seats(event_id, status);
CREATE INDEX idx_bookings_user        ON bookings(user_id);
CREATE INDEX idx_bookings_event       ON bookings(event_id);
CREATE INDEX idx_bookings_status      ON bookings(status);
CREATE INDEX idx_bookings_expires_at  ON bookings(expires_at) WHERE status = 'PENDING';
CREATE INDEX idx_events_date          ON events(event_date);
CREATE INDEX idx_events_status        ON events(status);
