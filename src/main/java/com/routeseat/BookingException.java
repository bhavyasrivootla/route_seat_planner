package com.routeseat;

/** Domain failure with a machine-readable code. */
public class BookingException extends RuntimeException {
    public enum Code { INVALID_REQUEST, NOT_FOUND, NO_SEATS, HOLD_EXPIRED, SEGMENT_UNAVAILABLE, INVALID_STATE }

    private final Code code;

    public BookingException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() { return code; }
}
