package com.routeseat.model;
/** preference may be null = no preference (treated as a soft preference otherwise). */
public record PassengerRequest(String name, SeatType preference) {}
