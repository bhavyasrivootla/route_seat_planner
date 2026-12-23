package com.routeseat.fare;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Set;
public record PeakWindow(String name, LocalTime start, LocalTime end, Set<DayOfWeek> days, BigDecimal multiplier) {}
