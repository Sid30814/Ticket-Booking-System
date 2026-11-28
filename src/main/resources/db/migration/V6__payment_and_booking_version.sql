-- ============================================================
-- V6: Real payment gateway support + optimistic lock on bookings
-- ============================================================

ALTER TABLE bookings ADD COLUMN payment_order_id VARCHAR(100);
ALTER TABLE bookings ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- One gateway order maps to exactly one booking (webhook lookup + safety)
CREATE UNIQUE INDEX uq_bookings_payment_order_id ON bookings(payment_order_id)
    WHERE payment_order_id IS NOT NULL;
