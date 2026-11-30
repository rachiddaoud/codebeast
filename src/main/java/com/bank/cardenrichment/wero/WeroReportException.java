package com.bank.cardenrichment.wero;

/** The report could not be opened; the message says why (not for our certificate, bad signature...). */
public class WeroReportException extends RuntimeException {

    public WeroReportException(String message) {
        super(message);
    }

    public WeroReportException(String message, Throwable cause) {
        super(message, cause);
    }
}
