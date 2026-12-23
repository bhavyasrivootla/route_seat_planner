# Route Seat Planner

A full-stack bus seat reservation and route analytics dashboard built with **Java 17**, **MySQL 8**, and a custom **HTML/CSS/JS** frontend (zero external web frameworks).

It models seats as **half-open route intervals** `[board_seq, alight_seq)` so multiple passengers can safely share the same physical seat on non-overlapping stretches of a trip, while preventing double-bookings under high concurrency using MySQL transactions and row-level locking.

---

## Features

- **Authentication & Persistent Sessions:** User registration and login with salted SHA-256 password hashing. Sessions are stored in a MySQL `sessions` table so logins survive server restarts.
- **Sidebar-Navigated Dashboard:** Clean single-page interface with **Overview**, **Live Seat Map**, **Book a Segment**, **My Bookings**, **Reports**, **Manifest**, and **Race Mode Tester**.
- **Live Seat-Segment Matrix:** Real-time occupancy table across all 20 physical seats (`1A`–`5D`) and 5 route stops (`Airport → Tech Park → Central Station → University → Downtown`), plus a **Reset Bus** control.
- **Segment Booking & Modifications:** Book any stop-to-stop segment, view active bookings with calculated fares, shorten trips for automatic partial refunds, or cancel bookings to immediately free up those segments.
- **Concurrency Stress Testing (Race Mode):** Simulates 30 simultaneous full-route booking requests against MySQL using row-level locks and verifies **`0` overlap violations**.
- **Analytics & Bottleneck Reports:** Live KPI cards (Seat-km Utilization %, Total Revenue, Yield per Seat-km, Seats Used), visual segment load bars flagging the **bottleneck** segment in red, and per-seat reuse counts.

### Advanced Features

1. **Zero-Waste Gap Scoring** – Minimizes fragmented empty seat gaps across stops.
2. **Bottleneck-Aware Dynamic Pricing** – Applies +15% surge on bottleneck segments and -10% off-peak discounts.
3. **Split-Ticket (Seat-Hop) Finder** – Suggests 1-transfer multi-seat routes when direct seats are full.
4. **Smart Waitlisting** – Queues passengers on `NO_SEATS` and auto-notifies them when cancellations or shortened trips free a seat.
5. **Stop-by-Stop Boarding Manifest** – Shows boarding, alighting, and staying-on passengers at every stop with one-click CSV export.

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
| `waitlist` | Waitlisted passenger requests (`id`, `trip_id`, `passenger_name`, `board_seq`, `alight_seq`, `status`) |
| `fare_breakdowns` & `booking_adjustments` | Fare calculations and shorten/cancel refund records |

### Extra Tables Setup (if starting fresh)

```sql
USE route_seat_planner;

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

CREATE TABLE IF NOT EXISTS waitlist (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  trip_id BIGINT NOT NULL,
  passenger_name VARCHAR(120) NOT NULL,
  board_seq INT NOT NULL,
  alight_seq INT NOT NULL,
  status ENUM('WAITING', 'NOTIFIED') NOT NULL DEFAULT 'WAITING',
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);