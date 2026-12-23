# Route Seat Planner

A full-stack bus seat reservation and route analytics dashboard built with **Java 17**, **MySQL 8**, and a custom **HTML/CSS/JS** frontend (zero external web frameworks).

It models seats as **half-open route intervals** `[board_seq, alight_seq)` so multiple passengers can safely share the same physical seat on non-overlapping stretches of a trip, while preventing double-bookings under high concurrency using MySQL transactions and row-level locking.

---

## Features

- **Authentication & Persistent Sessions:** User registration and login with salted SHA-256 password hashing. Sessions are stored in a MySQL `sessions` table so logins survive server restarts.
- **Sidebar-Navigated Dashboard:** Clean single-page interface with **Overview**, **Live Seat Map**, **Book a Segment**, **My Bookings**, **Reports**, and **Race Mode Tester**.
- **Live Seat-Segment Matrix:** Real-time occupancy table across all 20 physical seats (`1A`–`5D`) and 5 route stops (`Airport → Tech Park → Central Station → University → Downtown`), plus a **Reset Bus** control.
- **Segment Booking & Modifications:** Book any stop-to-stop segment, view active bookings with calculated fares, shorten trips for automatic partial refunds, or cancel bookings to immediately free up those segments.
- **Concurrency Stress Testing (Race Mode):** Simulates 30 simultaneous full-route booking requests against MySQL using row-level locks and verifies **`0` overlap violations**.
- **Analytics & Bottleneck Reports:** Live KPI cards (Seat-km Utilization %, Total Revenue, Yield per Seat-km, Seats Used), visual segment load bars flagging the **bottleneck** segment in red, and per-seat reuse counts.

---

## Tech Stack

- **Backend:** Java 17, `com.sun.net.httpserver`, Maven
- **Database:** MySQL 8 (transactions & row-level locking)
- **Frontend:** Vanilla HTML5, CSS3, JavaScript (Fetch API, `localStorage`)

---

## Database Schema

Key tables used in `route_seat_planner`:

| Table | Purpose |
| :--- | :--- |
| `users` | Registered accounts (`user_id`, `full_name`, `email`, `password_hash`, `role`) |
| `sessions` | Persistent login tokens linked to `users` (`token`, `user_id`, `created_at`) |
| `stops` | Ordered route stops (`seq`, `name`, `route_id`) |
| `seats` & `trip_seats` | Physical seat layout (`1A`–`5D`, `WINDOW` / `AISLE`) assigned to a trip |
| `bookings` | Confirmed and cancelled reservations using `[board_seq, alight_seq)` |
| `seat_holds` | Temporary holds during booking confirmation |
| `fare_breakdowns` & `booking_adjustments` | Fare calculations and shorten/cancel refund records |

### Extra Auth Tables Setup (if starting fresh)

```sql
CREATE TABLE IF NOT EXISTS users (
  user_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  full_name VARCHAR(100) NOT NULL,
  email VARCHAR(120) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  role ENUM('USER','ADMIN') NOT NULL DEFAULT 'USER',
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS sessions (
  token VARCHAR(64) PRIMARY KEY,
  user_id BIGINT NOT NULL,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE
);