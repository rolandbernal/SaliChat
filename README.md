# SaliChat — Real-Time Chat App (Java / Spring Boot)

> **Developed by:** Roland Bernal

A small but complete real-time chat system: **Spring Boot + WebSocket/STOMP + JWT auth + JPA/H2**, with a dependency-free browser UI served by the same app.

## Features

- **Accounts**: register / log in (BCrypt-hashed passwords, stateless JWT sessions).
- **Rooms**: create public rooms, see member counts, join a room, list joined state.
- **Real-time messaging**: STOMP over native WebSocket; messages are persisted and broadcast instantly to everyone in the room.
- **Typing indicator**: see when other room members are typing.
- **Message history**: last messages are stored in the database and reloaded when you open a room.
- **Authorization**:
  - REST endpoints require a valid JWT (except `/api/auth/**`).
  - STOMP `CONNECT` requires the JWT in the `Authorization` header.
  - Clients can only subscribe to / send to rooms they have joined.
  - Room history is only returned to members.
- **Frontend**: vanilla HTML/CSS/JS (no CDN, no build step) with login/register, room sidebar, chat bubbles, typing indicator, auto-reconnect.
- **Zero-setup database**: file-based H2 by default (data saved under `./data`).

## Tech stack

| Layer | Technology |
|---|---|
| Language / runtime | Java 21+ (built and tested on JDK 26) |
| Framework | Spring Boot 4.2.1 (Spring Web MVC, Spring Security, Spring WebSocket, Spring Data JPA) |
| Real-time | STOMP 1.2 over native WebSocket (`/ws`), in-memory simple broker |
| Auth | JWT (JJWT 0.13.0, HS256) + BCrypt |
| Database | H2 (file mode) — swap for MySQL/PostgreSQL |
| Build | Maven (wrapper included) |
| Frontend | HTML + CSS + vanilla JS |

## 
<img width="1366" height="768" alt="dashwhite1" src="https://github.com/user-attachments/assets/5897b0d2-6c9a-45e0-9a3d-fe38b7857e79" />

## 
<img width="1366" height="768" alt="dashblack1" src="https://github.com/user-attachments/assets/c9963fb7-8424-4efa-b315-2012bf441610" />

## 
<img width="1366" height="768" alt="room1" src="https://github.com/user-attachments/assets/54a6ad05-d596-4e1b-8e85-2f6f47e5cbfd" />

## 
<img width="1366" height="768" alt="room2" src="https://github.com/user-attachments/assets/8d877a30-682d-4d84-baed-9789263a3fa5" />


## Quick start

Prerequisites: **JDK 21 or newer** (JDK 26 recommended). Network access on the first run so Maven can download dependencies.

```powershell
cd salichat
.\mvnw.cmd spring-boot:run
```

Then open <http://localhost:8080>.

To try the real-time features:

1. Register as `alice` in one browser window.
2. Open an incognito window (or another browser) and register as `bob`.
3. As `alice`, click **+ New**, create a room (e.g. `general`).
4. In the second window, choose `general` from the room list and click **Join room**.
5. Chat from both windows — messages, typing indicators, and history work instantly.

Build a runnable jar instead:

```powershell
.\mvnw.cmd clean package
java -jar target\salichat-0.0.1-SNAPSHOT.jar
```

Run the tests:

```powershell
.\mvnw.cmd test
```

## Configuration

| Environment variable | Default | Purpose |
|---|---|---|
| `SERVER_PORT` | `8080` | HTTP port |
| `CHAT_DB_URL` | `jdbc:h2:file:./data/chatdb;DB_CLOSE_ON_EXIT=FALSE` | JDBC URL |
| `CHAT_DB_USERNAME` | `sa` | DB username |
| `CHAT_DB_PASSWORD` | *(empty)* | DB password |
| `CHAT_JWT_SECRET` | dev placeholder | HS256 signing secret, **must be ≥ 32 bytes**. Override in production! |
| `CHAT_JWT_EXPIRATION_MS` | `86400000` (24 h) | JWT lifetime |

All settings live in `src/main/resources/application.yml`.

### Switching to MySQL / PostgreSQL

1. Add the driver to `pom.xml` (e.g. `com.mysql:mysql-connector-j` or `org.postgresql:postgresql`).
2. Set `CHAT_DB_URL`, `CHAT_DB_USERNAME`, `CHAT_DB_PASSWORD` (and remove/override `driver-class-name` if needed).
3. `spring.jpa.hibernate.ddl-auto: update` creates the tables automatically for a demo; use Flyway/Liquibase migrations for production.

## REST API

All endpoints are under `/api`. Protected endpoints expect `Authorization: Bearer <token>`.

| Method | Path | Auth | Body / Query | Returns |
|---|---|---|---|---|
| POST | `/api/auth/register` | public | `{ "username", "password", "displayName"? }` | `201 { token, user }` |
| POST | `/api/auth/login` | public | `{ "username", "password" }` | `200 { token, user }` |
| GET | `/api/users/me` | JWT | — | current user |
| GET | `/api/rooms` | JWT | — | all rooms with `memberCount` and `joined` |
| POST | `/api/rooms` | JWT | `{ "name", "description"? }` | `201` created room (creator auto-joins) |
| POST | `/api/rooms/{roomId}/join` | JWT | — | joined room |
| GET | `/api/rooms/{roomId}/messages?limit=50` | JWT + member | — | last messages, oldest first (limit 1–200) |

Example:

```powershell
$auth = Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/auth/register `
  -ContentType 'application/json' -Body '{"username":"alice","password":"secret1","displayName":"Alice"}'
$headers = @{ Authorization = "Bearer $($auth.token)" }
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/rooms -Headers $headers `
  -ContentType 'application/json' -Body '{"name":"general","description":"Lobby"}'
Invoke-RestMethod -Uri http://localhost:8080/api/rooms -Headers $headers
```

## WebSocket / STOMP protocol

- Endpoint: `ws://localhost:8080/ws` (use `wss://` behind HTTPS).
- Subprotocol: `v12.stomp`. Heartbeats can be disabled (`heart-beat: 0,0`).
- Client → server destinations use the `/app` prefix; server → client broadcasts use `/topic`.

| Direction | Destination | Payload | Notes |
|---|---|---|---|
| Client → server | STOMP `CONNECT` | header `Authorization: Bearer <token>` | Required; otherwise the connection is rejected |
| Client → server | `SEND /app/rooms/{roomId}/send` | `{ "content": "Hello" }` | Must be a room member; max 2000 chars |
| Server → client | `SUBSCRIBE /topic/rooms/{roomId}` | `ChatMessage` JSON | Members only |
| Client → server | `SEND /app/rooms/{roomId}/typing` | `{ "typing": true }` | Not persisted |
| Server → client | `SUBSCRIBE /topic/rooms/{roomId}/typing` | `{ username, displayName, typing }` | Members only |
| Client → server | `SUBSCRIBE /user/queue/errors` | — | Receives `{ "error": "..." }` for failed sends |

`ChatMessage` JSON shape:

```json
{
  "id": 12,
  "roomId": 1,
  "senderId": 3,
  "senderUsername": "alice",
  "senderDisplayName": "Alice",
  "content": "Hello everyone!",
  "sentAt": "2026-12-31T10:15:30.123Z"
}
```

## Project structure

```
salichat/
├─ pom.xml
├─ mvnw / mvnw.cmd            # Maven wrapper
└─ src/
   ├─ main/
   │  ├─ java/com/example/chat/
   │  │  ├─ ChatApplication.java
   │  │  ├─ auth/              # JWT service, filter, AuthService/Controller, DTOs
   │  │  ├─ user/              # User entity, repository, /api/users/me
   │  │  ├─ room/              # Room + RoomMember entities, RoomService/Controller, DTOs
   │  │  ├─ message/           # Message entity, repository, MessageService, ChatMessage DTO
   │  │  ├─ chat/              # STOMP @MessageMapping controller, typing/send DTOs
   │  │  ├─ config/            # SecurityConfig, WebSocketConfig, StompAuthChannelInterceptor
   │  │  └─ common/            # ApiException, GlobalExceptionHandler
   │  └─ resources/
   │     ├─ application.yml
   │     └─ static/            # index.html, styles.css, app.js
   └─ test/java/com/example/chat/   # integration tests
```

## Requirements checklist — what you need to decide/provide

The app in this repo is a working starter built on sensible defaults. Before using it for real, answer these and I (or your team) can extend it:

### 1. Scope & features
- [ ] **Chat types**: public group rooms only (current), or also **1:1 direct messages** / private invite-only rooms?
- [ ] **Room policy**: can anyone create rooms and join freely (current), or do admins approve/manage rooms?
- [ ] **Message features**: edit/delete, replies/threads, attachments/images, emoji, mentions, read receipts, unread badges, search?
- [ ] **Presence**: online/offline status and "last seen"?
- [ ] **History**: how far back should history go? Pagination (scroll-up loading) vs fixed last 50?
- [ ] **Moderation**: report/kick/ban, profanity filter, admin roles?

### 2. Accounts & auth
- [ ] Open registration (current) or invite-only/admin-created accounts?
- [ ] Email verification, password reset, OAuth (Google/GitHub), 2FA?
- [ ] Roles/permissions (admin, moderator, member)?
- [ ] JWT lifetime and refresh-token strategy; server-side logout/revocation?

### 3. Non-functional requirements
- [ ] Expected **concurrent users** and messages/sec. (The in-memory broker is fine for a single node; for multiple app instances use a broker relay such as RabbitMQ or an external STOMP broker.)
- [ ] Latency target (typically < 200 ms on localhost/LAN).
- [ ] High availability / horizontal scaling / load balancing (needs sticky sessions or stateless auth + shared broker).
- [ ] Retention period, backups, data export.

### 4. Data & persistence
- [ ] Production database: MySQL, PostgreSQL, or H2 (dev only)?
- [ ] Schema migrations (Flyway/Liquibase) and naming conventions.
- [ ] Privacy/compliance: what data is stored, for how long, right to deletion, logging policy.

### 5. Security
- [ ] Strong `CHAT_JWT_SECRET` in production (≥ 32 random bytes), secrets manager.
- [ ] HTTPS/WSS termination (reverse proxy: Nginx, Caddy, cloud LB).
- [ ] Rate limiting / spam protection for auth and messaging.
- [ ] CORS/allowed origins: currently WebSocket allows any origin and the UI is same-origin. Restrict for production.
- [ ] Dependency and vulnerability scanning, audit logs.

### 6. UI / UX
- [ ] Is the bundled vanilla-JS UI enough, or do you want React/Vue/Angular?
- [ ] Desktop only or mobile-responsive/PWA? (The bundled layout is responsive but basic.)
- [ ] Branding, colors, dark/light themes, accessibility requirements, supported browsers.

### 7. Environment & delivery
- [ ] JDK version (21+ required; 26 used here), Maven wrapper included — nothing else to install for dev.
- [ ] Where will it run (local machine, Docker, VM, cloud PaaS)?
- [ ] CI/CD pipeline, test coverage expectations, monitoring (health endpoint, metrics).

### 8. What you actually need to do to run it now
1. Install **JDK 21+** and make sure `java -version` works.
2. Allow Maven to download dependencies on the first run (internet).
3. Run `.\mvnw.cmd spring-boot:run` and open `http://localhost:8080`.
4. For production: set `CHAT_JWT_SECRET`, switch the database, put the app behind HTTPS, and restrict WebSocket origins.

## Credits

**SaliChat** — designed and developed by **Roland Bernal**.

Built with Spring Boot, Spring WebSocket (STOMP), Spring Security, Spring Data JPA, H2, and JJWT.

## Known limitations (not implemented yet)

- Single-instance in-memory STOMP broker — no horizontal scaling without a broker relay.
- No direct messages, attachments, edit/delete, read receipts, unread counts, search, or user list.
- No refresh tokens, logout/revocation list, email verification, or password reset.
- No rate limiting, admin/moderation tools, or private rooms.
- History is capped to the latest 50–200 messages per request (no "load older" pagination).
- H2 `ddl-auto: update` is for convenience; use migrations in production.
- No SockJS fallback; native WebSocket is required (supported by all modern browsers).
