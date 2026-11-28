package com.tbs.ticketbooking.repository;

import com.tbs.ticketbooking.entity.Booking;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BookingRepository extends JpaRepository<Booking, UUID> {

    Page<Booking> findByUserId(UUID userId, Pageable pageable);

    Optional<Booking> findByIdAndUserId(UUID id, UUID userId);

    /**
     * Row-level write lock on a single booking (SELECT … FOR UPDATE).
     * Every state transition (pay, cancel, expire, webhook) goes through this,
     * so two transitions on the same booking are strictly serialized.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.paymentOrderId = :orderId")
    Optional<Booking> findByPaymentOrderIdForUpdate(@Param("orderId") String orderId);

    /**
     * IDs of PENDING bookings whose hold has expired. The scheduler then expires
     * each one in its own locked transaction (status is re-checked under lock).
     */
    @Query("SELECT b.id FROM Booking b WHERE b.status = 'PENDING' AND b.expiresAt < :now")
    List<UUID> findExpiredPendingBookingIds(@Param("now") Instant now);
}
