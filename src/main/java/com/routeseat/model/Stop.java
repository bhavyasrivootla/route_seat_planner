package com.routeseat.model;
import java.math.BigDecimal;
public record Stop(long id, int seq, String name, BigDecimal km, int offsetMin) {}
