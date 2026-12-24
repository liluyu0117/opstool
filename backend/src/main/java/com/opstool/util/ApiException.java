package com.opstool.util;

public class ApiException extends RuntimeException {

    private final String detail;

    public ApiException(String message) {
        this(message, null);
    }

    public ApiException(String message, String detail) {
        super(message);
        this.detail = detail;
    }

    /** Optional technical detail (raw driver message) for troubleshooting. */
    public String getDetail() {
        return detail;
    }
}
