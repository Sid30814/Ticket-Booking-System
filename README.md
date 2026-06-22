# Ticket Booking System

A full-stack movie ticket booking platform with live TMDB movie data, JWT authentication, interactive seat selection, and enterprise-grade concurrency handling using Redis and PostgreSQL.

## Features

- Live movie synchronization from TMDB API
- Interactive seat booking system (A1–E20 layout)
- JWT-based authentication and authorization
- 10-minute seat reservation with automatic expiry
- Triple-layer concurrency protection:
  - Redis Distributed Lock
  - PostgreSQL Pessimistic Lock (`FOR UPDATE`)
  - JPA Optimistic Lock (`@Version`)
- Movie details including poster, cast, runtime, and rating
- Flyway database migrations

---

## Tech Stack

| Layer | Technology |
|---------|------------|
| Backend | Spring Boot, Spring Security, Spring Data JPA |
| Database | PostgreSQL |
| Cache & Locking | Redis, Redisson |
| Migration | Flyway |
| Authentication | JWT |
| External API | TMDB |
| Frontend | HTML, CSS, JavaScript |

---

## Concurrency Strategy

```text
User Request
     │
     ▼
Redis Distributed Lock
     │
     ▼
PostgreSQL FOR UPDATE
     │
     ▼
JPA @Version Lock
```

Prevents double booking under high concurrency.

---

## Getting Started

### Prerequisites

- Java 21
- Maven 3.9+
- PostgreSQL 16
- Redis 7

### Configure TMDB API

```yaml
tmdb:
  api:
    key: YOUR_API_KEY
```

### Run Application

```bash
mvn spring-boot:run
```

Application runs at:

```text
http://localhost:8080
```

---

## API Endpoints

### Authentication

| Method | Endpoint |
|----------|----------|
| POST | `/api/auth/register` |
| POST | `/api/auth/login` |

### Movies

| Method | Endpoint |
|----------|----------|
| GET | `/api/events` |
| GET | `/api/events/{id}` |
| GET | `/api/events/{id}/seats` |

### Bookings

| Method | Endpoint |
|----------|----------|
| POST | `/api/bookings/reserve` |
| POST | `/api/bookings/pay` |
| DELETE | `/api/bookings/{id}` |
| GET | `/api/bookings` |

---

## Booking Flow

```text
Available
    │
Reserve Seat
    │
    ▼
PENDING (10 min hold)
    │
 ┌──┴──┐
 │     │
Pay  Expire
 │     │
 ▼     ▼
BOOKED AVAILABLE
```

---

## Project Structure

```text
src
├── config
├── controller
├── dto
├── entity
├── repository
├── service
├── static
└── db/migration
```

---

## Key Highlights

- Real-time movie data integration using TMDB API
- Distributed locking with Redis
- Database-level concurrency control using PostgreSQL
- Automatic seat hold expiry and release
- Secure JWT authentication
- Production-ready Spring Boot architecture