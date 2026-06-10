# Ticket Booking System 🎟️

**Concurrent seat reservation with TTL-based locking, payment timeout handling, and double-booking prevention under high load.**

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend | Spring Boot 3.2, Spring Security (JWT), Spring Data JPA |
| Database | PostgreSQL 16 |
| Cache / Lock | Redis 7 + Redisson (distributed lock) |
| Migrations | Flyway |
| Infrastructure | Docker + Docker Compose |
| Testing | JUnit 5 + Testcontainers |

---

## Concurrency Strategy (3 Layers)

```
L1 — Redisson distributed lock (per event, 30s lease)
     Prevents concurrent seat-hold attempts across JVM instances
L2 — PostgreSQL pessimistic write lock (SELECT ... FOR UPDATE)
     Belt-and-suspenders inside the lock critical section
L3 — JPA @Version optimistic lock on Seat entity
     Catches any race that bypasses L1+L2 (e.g. direct DB writes)
```

---

## Prerequisites

| Tool | Version | Install |
|---|---|---|
| Java | 21 LTS | https://adoptium.net/temurin/releases/?version=21 |
| Maven | 3.9.6 | Already at `C:\Users\Asus\tools\apache-maven-3.9.6` |
| Docker Desktop | Latest | https://www.docker.com/products/docker-desktop/ |

### Environment Variables (set once)
```
JAVA_HOME = C:\Program Files\Eclipse Adoptium\jdk-21.x.x.x-hotspot
PATH      += %JAVA_HOME%\bin
PATH      += C:\Users\Asus\tools\apache-maven-3.9.6\bin
```

---

## Quick Start

### 1. Start infrastructure (PostgreSQL + Redis)
```bash
docker compose up postgres redis -d
```

### 2. Run the application
```bash
mvn spring-boot:run
```

### 3. Run all tests (requires Docker for Testcontainers)
```bash
mvn test
```

### 4. Full stack with Docker
```bash
docker compose up --build
```

---

## API Reference

### Auth
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| POST | `/api/auth/register` | Public | Register + get JWT |
| POST | `/api/auth/login` | Public | Login + get JWT |

### Events
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| GET | `/api/events` | Public | List available events (paginated) |
| GET | `/api/events/{id}` | Public | Get event details |
| GET | `/api/events/{id}/seats` | Public | Get available seats |
| POST | `/api/events` | ADMIN | Create event |

### Bookings
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| POST | `/api/bookings/reserve` | USER | Hold seats (starts TTL) |
| POST | `/api/bookings/pay` | USER | Confirm payment |
| DELETE | `/api/bookings/{id}` | USER | Cancel booking |
| GET | `/api/bookings` | USER | My bookings |
| GET | `/api/bookings/{id}` | USER | Booking detail |

---

## Example Flow

```bash
# 1. Register
curl -X POST http://localhost:8080/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","email":"alice@example.com","password":"secret123"}'

# → { "token": "eyJ...", "username": "alice", "role": "USER" }

# 2. Reserve seats (10-minute hold starts)
curl -X POST http://localhost:8080/api/bookings/reserve \
  -H "Authorization: Bearer eyJ..." \
  -H "Content-Type: application/json" \
  -d '{"eventId":"<uuid>","seatIds":["<seat-uuid>"]}'

# → { "id":"<booking-uuid>", "status":"PENDING", "expiresAt":"..." }

# 3. Pay within 10 minutes
curl -X POST http://localhost:8080/api/bookings/pay \
  -H "Authorization: Bearer eyJ..." \
  -H "Content-Type: application/json" \
  -d '{"bookingId":"<booking-uuid>","paymentRef":"PAY-XYZ-001"}'

# → { "status":"CONFIRMED", "confirmedAt":"..." }
```

---

## Project Structure

```
src/
├── main/java/com/tbs/ticketbooking/
│   ├── config/          # Security, JWT, Redis, Redisson
│   ├── controller/      # Auth, Event, Booking REST controllers
│   ├── dto/             # Request/Response DTOs
│   ├── entity/          # JPA Entities (User, Event, Seat, Booking)
│   ├── exception/       # Global exception handler (RFC 7807)
│   ├── repository/      # Spring Data JPA repositories
│   └── service/
│       └── impl/        # BookingServiceImpl, AuthServiceImpl,
│                        # EventServiceImpl, BookingExpiryScheduler
└── main/resources/
    ├── application.yml
    └── db/migration/    # Flyway SQL migrations (V1, V2)
```
