# Route Seat Planner

Java 17 + MySQL 8 seat booking for multi-stop shuttle routes: segment-based seat reuse, preference/group seating,
concurrency-safe holds, distance- and demand-aware fares, segment modification, and bottleneck analytics.

## Run
```bash
mysql -u root -p < sql/schema.sql && mysql -u root -p < sql/seed.sql
export RSP_DB_URL='jdbc:mysql://localhost:3306/route_seat_planner?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true' RSP_DB_USER=root RSP_DB_PASS=...
mvn -q compile exec:java            # runs Demo (resets trip 1 each run)
# DB-free logic tests (no Maven/MySQL needed):
javac -d out $(find src -name '*.java') && java -cp out com.routeseat.PureLogicTests
```

## Model
A stop has a `seq` (1..N). A passenger occupies the **half-open interval `[board_seq, alight_seq)`** on one seat,
so Alice 1->3 and Bob 3->5 share a seat; two segments conflict iff `b1 < a2 AND b2 < a1`.

| Table | Purpose |
|---|---|
| routes, stops(km, minutes_from_start) | geometry; fare distance and boarding time |
| vehicles, seats(row, col, type) | physical layout (2+2 demo: A/D window, B/C aisle) |
| trips, trip_seats | scheduled run; `trip_seats` is also the per-trip lock anchor (trigger-populated) |
| fare_configs, peak_rules, demand_rules | base/per-km/min fare, time-of-day windows, load tiers |
| seat_holds | short-lived reservations with `expires_at` and the quoted price lock |
| bookings (+ `booking_ref` per group) | confirmed seat-segments |
| fare_breakdowns | 1:1 fare snapshot per booking (updated on modification) |
| booking_adjustments | audit of SHORTEN / EXTEND / CANCEL with fare delta and refund |

## How each requirement is met
- **Fare** (`FareCalculator`): rule pipeline base -> distance -> peak (matched on *boarding time at the passenger's stop*) -> demand (busiest segment load % in the requested range) -> total with minimum floor, BigDecimal HALF_UP. Persisted per booking in `fare_breakdowns`.
- **Segment reuse** (`SegmentMath`, `TripRepository.loadOccupancy`): occupancy = confirmed bookings + unexpired ACTIVE holds; seats free iff no overlapping interval.
- **Preference & group** (`SeatAllocator`): slide an n-seat window over free seats ordered by (row, col); cost = column gaps + aisle crossing + row breaks + 25 per unmet preference + 0.5 x fragmentation slack. Slack is the unused stops either side of the new segment on that seat, so a request lands where it chains onto an existing booking (Bob takes Alice's seat) and keeps long free runs intact. Preferences are soft.
- **Holds & concurrency**: every write transaction first does `SELECT ... FROM trip_seats WHERE trip_id=? ORDER BY seat_id FOR UPDATE` (READ COMMITTED => row locks only, fixed order => no deadlocks). Under that lock it re-reads occupancy, allocates and inserts, so double-booking an overlapping segment is impossible, and different trips never block each other. Expiry is judged by `expires_at > NOW(3)` on the DB clock; `HoldSweeper` only tidies status. Confirm re-locks, requires all of the token's holds to be live, and re-prices with the **price lock stored on the hold**, so the quote shown is the quote honoured. Deadlock/lock-timeout are retried (`Db.tx`).
- **Modification**: *shorten* always works and refunds the difference; *extend* needs the same seat free on `[oldAlight, newAlight)` (else `SEGMENT_UNAVAILABLE` with the farthest reachable stop). Both reuse the booking's price lock, so the difference reflects distance only. *Cancel* is per passenger (partial group cancel) with tiered refund (`RefundPolicy`: >=60 min 100%, >=15 min 50%, else 0).
- **Reporting** (`ReportingService`, pure SQL): per-segment load with bottleneck flag, seat-km utilization and revenue per seat-km, per-seat reuse, historical route bottlenecks, and an overlap audit query that must return 0.

## Assumptions / extension points
- Stop `seq` contiguous from 1; km and minutes increase with seq. A booking's segment validity is enforced in code (add a stops FK via a denormalised `route_id` if you want it in the schema).
- Demand multiplier uses load at quote time before the new seats are added. Group members share one segment.
- Locking all seat rows of a trip is simple and ideal for shuttle-sized vehicles (<~100 seats). For very large vehicles, lock only candidate seats in seat_id order after a pre-filter.
- Use a connection pool (HikariCP) and JUnit in a real build; `Db`/`PureLogicTests` are deliberately dependency-free.
