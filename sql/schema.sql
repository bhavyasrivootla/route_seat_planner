-- Route Seat Planner schema (MySQL 8.0+, InnoDB)
CREATE DATABASE IF NOT EXISTS route_seat_planner CHARACTER SET utf8mb4;
USE route_seat_planner;

CREATE TABLE routes (
  route_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name     VARCHAR(100) NOT NULL UNIQUE
) ENGINE=InnoDB;

-- seq is 1..N contiguous per route; km and minutes must increase with seq (validated at load time)
CREATE TABLE stops (
  stop_id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  route_id           BIGINT NOT NULL,
  seq                INT NOT NULL,
  name               VARCHAR(100) NOT NULL,
  km_from_start      DECIMAL(8,2) NOT NULL,
  minutes_from_start INT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_route_seq (route_id, seq),
  CONSTRAINT fk_stops_route FOREIGN KEY (route_id) REFERENCES routes(route_id),
  CONSTRAINT ck_stop_vals CHECK (seq >= 1 AND km_from_start >= 0 AND minutes_from_start >= 0)
) ENGINE=InnoDB;

CREATE TABLE vehicles (
  vehicle_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  plate      VARCHAR(20) NOT NULL UNIQUE
) ENGINE=InnoDB;

CREATE TABLE seats (
  seat_id    BIGINT AUTO_INCREMENT PRIMARY KEY,
  vehicle_id BIGINT NOT NULL,
  label      VARCHAR(6) NOT NULL,
  row_no     INT NOT NULL,
  col_no     INT NOT NULL,
  seat_type  ENUM('WINDOW','AISLE','MIDDLE') NOT NULL,
  UNIQUE KEY uq_seat_label (vehicle_id, label),
  UNIQUE KEY uq_seat_pos   (vehicle_id, row_no, col_no),
  CONSTRAINT fk_seats_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicles(vehicle_id)
) ENGINE=InnoDB;

CREATE TABLE trips (
  trip_id      BIGINT AUTO_INCREMENT PRIMARY KEY,
  route_id     BIGINT NOT NULL,
  vehicle_id   BIGINT NOT NULL,
  departure_at DATETIME NOT NULL,
  status       ENUM('SCHEDULED','DEPARTED','CANCELLED') NOT NULL DEFAULT 'SCHEDULED',
  KEY ix_trip_route (route_id, departure_at),
  CONSTRAINT fk_trips_route   FOREIGN KEY (route_id)   REFERENCES routes(route_id),
  CONSTRAINT fk_trips_vehicle FOREIGN KEY (vehicle_id) REFERENCES vehicles(vehicle_id)
) ENGINE=InnoDB;

-- One row per (trip, seat). Doubles as the LOCK ANCHOR: every booking/hold/modify
-- transaction locks a trip's rows here (ORDER BY seat_id) before touching occupancy.
CREATE TABLE trip_seats (
  trip_id BIGINT NOT NULL,
  seat_id BIGINT NOT NULL,
  PRIMARY KEY (trip_id, seat_id),
  CONSTRAINT fk_ts_trip FOREIGN KEY (trip_id) REFERENCES trips(trip_id),
  CONSTRAINT fk_ts_seat FOREIGN KEY (seat_id) REFERENCES seats(seat_id)
) ENGINE=InnoDB;

CREATE TRIGGER trg_trip_seats AFTER INSERT ON trips FOR EACH ROW
  INSERT INTO trip_seats (trip_id, seat_id)
  SELECT NEW.trip_id, seat_id FROM seats WHERE vehicle_id = NEW.vehicle_id;

-- ---------- fare rules ----------
CREATE TABLE fare_configs (
  route_id     BIGINT PRIMARY KEY,
  base_fare    DECIMAL(10,2) NOT NULL,
  per_km_rate  DECIMAL(10,4) NOT NULL,
  min_fare     DECIMAL(10,2) NOT NULL,
  currency     CHAR(3) NOT NULL DEFAULT 'INR',
  CONSTRAINT fk_fc_route FOREIGN KEY (route_id) REFERENCES routes(route_id)
) ENGINE=InnoDB;

CREATE TABLE peak_rules (
  rule_id    BIGINT AUTO_INCREMENT PRIMARY KEY,
  route_id   BIGINT NOT NULL,
  name       VARCHAR(60) NOT NULL,
  start_time TIME NOT NULL,
  end_time   TIME NOT NULL,                 -- exclusive
  days       SET('MON','TUE','WED','THU','FRI','SAT','SUN') NOT NULL,
  multiplier DECIMAL(6,3) NOT NULL,
  CONSTRAINT fk_pr_route FOREIGN KEY (route_id) REFERENCES routes(route_id)
) ENGINE=InnoDB;

-- Highest min_load_pct <= bottleneck load at quote time wins
CREATE TABLE demand_rules (
  rule_id      BIGINT AUTO_INCREMENT PRIMARY KEY,
  route_id     BIGINT NOT NULL,
  min_load_pct DECIMAL(5,2) NOT NULL,
  multiplier   DECIMAL(6,3) NOT NULL,
  CONSTRAINT fk_dr_route FOREIGN KEY (route_id) REFERENCES routes(route_id)
) ENGINE=InnoDB;

-- ---------- holds & bookings ----------
-- Segment is the half-open interval [board_seq, alight_seq) over stop sequence numbers.
CREATE TABLE seat_holds (
  hold_id         BIGINT AUTO_INCREMENT PRIMARY KEY,
  hold_token      CHAR(36) NOT NULL,
  trip_id         BIGINT NOT NULL,
  seat_id         BIGINT NOT NULL,
  passenger_name  VARCHAR(100) NOT NULL,
  board_seq       INT NOT NULL,
  alight_seq      INT NOT NULL,
  -- price lock quoted at hold time (honoured at confirmation)
  peak_rule_name    VARCHAR(60) NULL,
  peak_multiplier   DECIMAL(6,3) NOT NULL,
  demand_multiplier DECIMAL(6,3) NOT NULL,
  load_pct          DECIMAL(5,2) NOT NULL,
  quoted_total      DECIMAL(10,2) NOT NULL,
  status          ENUM('ACTIVE','CONVERTED','RELEASED','EXPIRED') NOT NULL DEFAULT 'ACTIVE',
  expires_at      DATETIME(3) NOT NULL,
  created_at      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY ix_hold_token (hold_token),
  KEY ix_hold_occ (trip_id, seat_id, status, expires_at),
  CONSTRAINT fk_hold_ts FOREIGN KEY (trip_id, seat_id) REFERENCES trip_seats(trip_id, seat_id),
  CONSTRAINT ck_hold_seg CHECK (board_seq < alight_seq)
) ENGINE=InnoDB;

CREATE TABLE bookings (
  booking_id     BIGINT AUTO_INCREMENT PRIMARY KEY,
  booking_ref    CHAR(36) NOT NULL,           -- shared by every passenger of one group
  trip_id        BIGINT NOT NULL,
  seat_id        BIGINT NOT NULL,
  passenger_name VARCHAR(100) NOT NULL,
  board_seq      INT NOT NULL,
  alight_seq     INT NOT NULL,
  status         ENUM('CONFIRMED','CANCELLED') NOT NULL DEFAULT 'CONFIRMED',
  fare_paid      DECIMAL(10,2) NOT NULL,
  created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY ix_booking_ref (booking_ref),
  KEY ix_booking_occ (trip_id, seat_id, status, board_seq, alight_seq),
  CONSTRAINT fk_bk_ts FOREIGN KEY (trip_id, seat_id) REFERENCES trip_seats(trip_id, seat_id),
  CONSTRAINT ck_bk_seg CHECK (board_seq < alight_seq)
) ENGINE=InnoDB;

CREATE TABLE fare_breakdowns (
  booking_id        BIGINT PRIMARY KEY,
  distance_km       DECIMAL(8,2)  NOT NULL,
  base_fare         DECIMAL(10,2) NOT NULL,
  distance_charge   DECIMAL(10,2) NOT NULL,
  peak_rule_name    VARCHAR(60) NULL,
  peak_multiplier   DECIMAL(6,3) NOT NULL,
  demand_multiplier DECIMAL(6,3) NOT NULL,
  load_pct          DECIMAL(5,2) NOT NULL,
  subtotal          DECIMAL(10,2) NOT NULL,
  total             DECIMAL(10,2) NOT NULL,
  currency          CHAR(3) NOT NULL,
  computed_at       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  CONSTRAINT fk_fb_booking FOREIGN KEY (booking_id) REFERENCES bookings(booking_id)
) ENGINE=InnoDB;

CREATE TABLE booking_adjustments (
  adjustment_id BIGINT AUTO_INCREMENT PRIMARY KEY,
  booking_id    BIGINT NOT NULL,
  type          ENUM('SHORTEN','EXTEND','CANCEL') NOT NULL,
  old_alight    INT NOT NULL,
  new_alight    INT NOT NULL,
  old_fare      DECIMAL(10,2) NOT NULL,
  new_fare      DECIMAL(10,2) NOT NULL,
  fare_delta    DECIMAL(10,2) NOT NULL,       -- new - old (positive = extra charge)
  refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0,
  created_at    DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY ix_adj_booking (booking_id),
  CONSTRAINT fk_adj_booking FOREIGN KEY (booking_id) REFERENCES bookings(booking_id)
) ENGINE=InnoDB;
