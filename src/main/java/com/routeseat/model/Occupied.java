package com.routeseat.model;
/** A seat is taken over [board, alight) by a confirmed booking or a live hold. */
public record Occupied(long seatId, int board, int alight) {}
