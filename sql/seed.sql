USE route_seat_planner;

INSERT INTO routes (name) VALUES ('Airport - Downtown Express');
SET @r = LAST_INSERT_ID();

INSERT INTO stops (route_id, seq, name, km_from_start, minutes_from_start) VALUES
 (@r,1,'Airport',        0,  0),
 (@r,2,'Tech Park',      8, 15),
 (@r,3,'Central Station',15, 30),
 (@r,4,'University',     22, 45),
 (@r,5,'Downtown',       30, 60);

INSERT INTO fare_configs VALUES (@r, 20.00, 6.0000, 30.00, 'INR');
INSERT INTO peak_rules (route_id,name,start_time,end_time,days,multiplier) VALUES
 (@r,'Morning peak','07:00:00','10:00:00','MON,TUE,WED,THU,FRI',1.250),
 (@r,'Evening peak','17:00:00','20:00:00','MON,TUE,WED,THU,FRI',1.300);
INSERT INTO demand_rules (route_id,min_load_pct,multiplier) VALUES
 (@r,60,1.100),(@r,80,1.250),(@r,95,1.400);

INSERT INTO vehicles (plate) VALUES ('TS09-SH-1001');
SET @v = LAST_INSERT_ID();

-- 5 rows x 4 columns (2+2 layout): col1,col4 = WINDOW; col2,col3 = AISLE (across the aisle from each other)
INSERT INTO seats (vehicle_id,label,row_no,col_no,seat_type)
SELECT @v, CONCAT(r.n, CHAR(64+c.n)), r.n, c.n, IF(c.n IN (1,4),'WINDOW','AISLE')
FROM (SELECT 1 n UNION SELECT 2 UNION SELECT 3 UNION SELECT 4 UNION SELECT 5) r
CROSS JOIN (SELECT 1 n UNION SELECT 2 UNION SELECT 3 UNION SELECT 4) c;

-- trg_trip_seats populates trip_seats automatically
INSERT INTO trips (route_id,vehicle_id,departure_at) VALUES
 (@r,@v,TIMESTAMP(CURDATE() + INTERVAL 1 DAY,'08:00:00')),
 (@r,@v,TIMESTAMP(CURDATE() + INTERVAL 1 DAY,'13:00:00'));
