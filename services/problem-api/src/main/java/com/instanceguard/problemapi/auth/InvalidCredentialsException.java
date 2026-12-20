package com.instanceguard.problemapi.auth;

/** Raised for any failed login attempt; the response never reveals whether the username exists. */
public class InvalidCredentialsException extends RuntimeException {

    public InvalidCredentialsException() {
        super("Invalid username or password");
    }
}
