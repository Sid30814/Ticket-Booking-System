package com.tbs.ticketbooking.repository;

import com.tbs.ticketbooking.entity.Seat;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SeatRepository extends JpaRepository<Seat, UUID> {

    List<Seat> findByEventIdAndStatus(UUID eventId, Seat.SeatStatus status);

    /**
     * Pessimistic write lock on selected seats — used inside the distributed-lock
     * critical section to prevent concurrent modifications at the DB row level.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    // ORDER BY id → every transaction locks rows in the same order (no deadlocks
    // when two requests ask for overlapping seat sets like [A1,A2] and [A2,A1]).
    @Query("SELECT s FROM Seat s WHERE s.id IN :ids ORDER BY s.id")
    List<Seat> findByIdsWithLock(@Param("ids") List<UUID> ids);

    @Modifying
    @Query("UPDATE Seat s SET s.status = :status WHERE s.id IN :ids")
    int updateStatusByIds(@Param("ids") List<UUID> ids, @Param("status") Seat.SeatStatus status);

    long countByEventIdAndStatus(UUID eventId, Seat.SeatStatus status);
}
