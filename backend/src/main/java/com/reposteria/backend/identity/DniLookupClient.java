package com.reposteria.backend.identity;

public interface DniLookupClient {
    DniLookupResult lookup(String dni);

    record DniLookupResult(Status status, String names, String surnames) {
        public enum Status {
            FOUND,
            NOT_FOUND,
            INCOMPLETE,
            INVALID_RESPONSE,
            INVALID_TOKEN,
            QUOTA_LIMITED,
            TIMEOUT,
            UNAVAILABLE,
            EXTERNAL_ERROR
        }
    }
}
