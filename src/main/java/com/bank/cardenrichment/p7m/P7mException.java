package com.bank.cardenrichment.p7m;

/** The .p7m file could not be opened: not CMS, no key for us, bad signature... The message says which. */
public class P7mException extends RuntimeException {

    public P7mException(String message) {
        super(message);
    }

    public P7mException(String message, Throwable cause) {
        super(message, cause);
    }
}
