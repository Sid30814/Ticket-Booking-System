package com.tbs.ticketbooking.repository;

import com.tbs.ticketbooking.entity.Booking;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BookingRepository extends JpaRepository<Booking, UUID> {

    Page<Booking> findByUserId(UUID userId, Pageable pageable);

    Optional<Booking> findByIdAndUserId(UUID id, UUID userId);

    /**
     * Find all PENDING bookings whose TTL has expired — used by the scheduler
     * to release seat holds automatically.
     */
    @Query("SELECT b FROM Booking b WHERE b.status = 'PENDING' AND b.expiresAt < :now")
    List<Booking> findExpiredPendingBookings(@Param("now") Instant now);

    @Modifying
    @Query("UPDATE Booking b SET b.status = :status, b.cancelledAt = :now " +
           "WHERE b.id IN :ids")
    int bulkUpdateStatus(@Param("ids") List<UUID> ids,
                         @Param("status") Booking.BookingStatus status,
                         @Param("now") Instant now);
}
