package com.djzy.assistant.management.service;

/** Safe user-facing status for a directory scan or import. */
public final class DirectorySourceException extends RuntimeException {
    public DirectorySourceException(String message) { super(message); }
    public DirectorySourceException(String message,Throwable cause) { super(message,cause); }
}
