# 🎬 Ticket Booking System

**A full-stack movie ticket booking platform with real-time data from TMDB, a premium dark-mode UI, and enterprise-grade concurrency handling using a 3-layer Redis + PostgreSQL locking strategy.**

---

## ✨ Features

- 🎥 **Live Movie Data** — Syncs "Now Playing" movies from the TMDB API on startup, including posters, cast, rating, and runtime
- 🛡️ **3-Layer Concurrency** — Redis distributed lock + PostgreSQL `FOR UPDATE` + JPA `@Version` optimistic lock prevents double-booking under high load
- ⏳ **TTL-Based Seat Hold** — Seats are reserved for 10 minutes; unpaid holds are auto-released every 60 seconds by a scheduled background job
- 🎭 **Interactive Seat Map** — A-E row layout (A1–E20) just like a real movie hall, with live seat status (Available / Reserved / Booked)
- 🔐 **JWT Auth** — Stateless authentication with Spring Security; all booking endpoints require a valid token
- 💺 **Movie Details Page** — Shows movie overview, ⭐ TMDB rating, ⏳ runtime, and 🎭 cast before you pick your seats
- 🗄️ **Flyway Migrations** — Database schema versioned and auto-applied on startup (V1 → V4)

---

## 🛠️ Tech Stack

| Layer | Technology |
|---|---|
| **Backend** | Spring Boot 3.2, Spring Security (JWT), Spring Data JPA |
| **Database** | PostgreSQL 16 |
| **Cache / Lock** | Redis 7 + Redisson (distributed lock) |
| **Migrations** | Flyway (V1–V4) |
| **External API** | TMDB API (The Movie Database) |
| **Frontend** | Vanilla HTML, CSS (glassmorphism dark mode), JavaScript |

---

## 🔒 Concurrency Strategy (3 Layers)

This is the core engineering achievement of this project — the same architecture used by BookMyShow and Ticketmaster.

```
User clicks "Book Seat A5"
        │
        ▼
L1 ── REDIS DISTRIBUTED LOCK  (Redisson, 30s lease per event)
       "Only ONE thread across ALL server instances can process this event at a time"
        │
        ▼
L2 ── POSTGRESQL PESSIMISTIC LOCK  (SELECT ... FOR UPDATE on seat rows)
       "Lock the exact seat rows in the DB — no other transaction can touch them"
        │
        ▼
L3 ── JPA @VERSION OPTIMISTIC LOCK  (version column on Seat entity)
       "If version changed between read and write → throw exception → rollback"
```

**Why 3 layers?**
- L1 (Redis) works across multiple server instances
- L2 (PostgreSQL) protects at the database row level
- L3 (JPA) catches direct DB writes that bypass the application

---

## 📋 Prerequisites

| Tool | Version | Install |
|---|---|---|
| Java | 21 LTS | https://adoptium.net/temurin/releases/?version=21 |
| Maven | 3.9.6 | `C:\Users\Asus\tools\apache-maven-3.9.6` |
| PostgreSQL | 16 | https://www.postgresql.org/download/windows/ |
| Redis | 7.x | Memurai (Windows): https://www.memurai.com/ |

### Environment Variables
```
JAVA_HOME = C:\Program Files\Eclipse Adoptium\jdk-21.x.x.x-hotspot
PATH      += %JAVA_HOME%\bin
PATH      += C:\Users\Asus\tools\apache-maven-3.9.6\bin
```

---

## 🚀 Quick Start

### 1. Set up PostgreSQL
```sql
-- In psql or pgAdmin, run once:
CREATE DATABASE ticketbooking;
-- Username: postgres  Password: postgres  Port: 5432
```

### 2. Start Redis
```bash
# If using Memurai (Windows service), it starts automatically.
# Verify it is running on port 6379.
memurai-cli ping    # should reply: PONG
```

### 3. Add your TMDB API Key
In `src/main/resources/application.yml`:
```yaml
tmdb:
  api:
    key: YOUR_TMDB_API_KEY_HERE
```
Get a free key at: https://www.themoviedb.org/settings/api

### 4. Run the Application
```bash
mvn spring-boot:run
```
On startup, the app will:
1. Auto-run Flyway migrations (V1 → V4)
2. Call TMDB API to fetch the top 5 "Now Playing" movies in India
3. Seed 100 seats per movie (Rows A–E, 20 seats each)
4. Start serving at `http://localhost:8080`

### 5. Open the UI
Navigate to: **http://localhost:8080**

---

## 🗄️ View the Database

Use PowerShell to inspect your data at any time (no need to restart the app):

```powershell
# View all registered users
$env:PGPASSWORD='postgres'; & "C:\Program Files\PostgreSQL\16\bin\psql.exe" -U postgres -d ticketbooking -c "SELECT username, email, role, created_at FROM users;"

# View all movies with metadata
$env:PGPASSWORD='postgres'; & "C:\Program Files\PostgreSQL\16\bin\psql.exe" -U postgres -d ticketbooking -c "SELECT name, rating, runtime, available_seats, cast_members FROM events;"

# View all bookings with user and movie info
$env:PGPASSWORD='postgres'; & "C:\Program Files\PostgreSQL\16\bin\psql.exe" -U postgres -d ticketbooking -c "SELECT u.username, e.name, b.status, b.total_amount FROM bookings b JOIN users u ON b.user_id=u.id JOIN events e ON b.event_id=e.id;"

# View seats for a specific movie
$env:PGPASSWORD='postgres'; & "C:\Program Files\PostgreSQL\16\bin\psql.exe" -U postgres -d ticketbooking -c "SELECT seat_number, status FROM seats WHERE event_id=(SELECT id FROM events LIMIT 1) ORDER BY seat_number;"
```

> 💡 **Tip:** Install **pgAdmin 4** (free) for a full visual database browser.

---

## 📡 API Reference

### Auth
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| POST | `/api/auth/register` | Public | Register + get JWT |
| POST | `/api/auth/login` | Public | Login + get JWT |

### Events
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| GET | `/api/events` | Public | List movies (paginated) |
| GET | `/api/events/{id}` | Public | Get movie details (includes cast, rating, runtime) |
| GET | `/api/events/{id}/seats` | Public | Get seat map |

### Bookings
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| POST | `/api/bookings/reserve` | USER | Hold seats — starts 10-min TTL |
| POST | `/api/bookings/pay` | USER | Confirm payment → CONFIRMED |
| DELETE | `/api/bookings/{id}` | USER | Cancel booking |
| GET | `/api/bookings` | USER | My bookings |
| GET | `/api/bookings/{id}` | USER | Booking detail |

---

## 🔄 Booking Lifecycle

```
[User selects seats] → PENDING (10-min hold, seats = RESERVED)
                            │
              ┌─────────────┴──────────────┐
              │                            │
         [User pays]             [Timer expires / no payment]
              │                            │
          CONFIRMED                    CANCELLED
       (seats = BOOKED)           (seats = AVAILABLE again)
```

The `BookingExpiryScheduler` runs **every 60 seconds** and auto-cancels all expired PENDING bookings, releasing seats back to the pool.

---

## 🗂️ Project Structure

```
src/
├── main/java/com/tbs/ticketbooking/
│   ├── config/
│   │   ├── DatabaseSeeder.java      # Seeds TMDB movies on startup
│   │   ├── RedisConfig.java         # Redisson client + RedisTemplate
│   │   ├── SecurityConfig.java      # JWT filter chain
│   │   └── JwtAuthenticationFilter.java
│   ├── controller/                  # REST: Auth, Event, Booking
│   ├── dto/
│   │   ├── TmdbMovieResponse.java   # TMDB "Now Playing" response
│   │   ├── TmdbPageResponse.java    # TMDB page wrapper
│   │   ├── TmdbMovieDetailsResponse.java  # Credits + runtime
│   │   ├── TmdbCreditsResponse.java
│   │   └── TmdbCastMember.java
│   ├── entity/                      # JPA Entities: User, Event, Seat, Booking
│   ├── exception/                   # GlobalExceptionHandler (RFC 7807)
│   ├── repository/
│   │   └── SeatRepository.java      # Contains @Lock(PESSIMISTIC_WRITE) query
│   └── service/
│       ├── TmdbSyncService.java     # Fetches movies + cast from TMDB
│       └── impl/
│           ├── BookingServiceImpl.java      # 3-layer concurrency logic
│           ├── BookingExpiryScheduler.java  # Auto-release expired holds
│           ├── AuthServiceImpl.java
│           └── EventServiceImpl.java
└── main/resources/
    ├── application.yml
    ├── static/
    │   ├── index.html               # Home page — movie grid with posters
    │   ├── seat-selection.html      # Seat map + movie details panel
    │   ├── booking-confirmation.html
    │   └── login.html
    └── db/migration/
        ├── V1__init_schema.sql      # Initial tables: users, events, seats, bookings
        ├── V2__seed_data.sql        # (superseded by TMDB live sync)
        ├── V3__add_image_url.sql    # Movie poster URL column
        └── V4__add_movie_metadata.sql  # cast_members, rating, runtime columns
```

---

## 🎯 Example API Flow (curl)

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
