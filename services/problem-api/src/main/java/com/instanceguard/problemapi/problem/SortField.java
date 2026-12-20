package com.instanceguard.problemapi.problem;

/** Allow-listed sort keys for {@code GET /api/v1/problems}. */
public enum SortField {
    LAST_SEEN_AT("lastSeenAt"),
    FIRST_SEEN_AT("firstSeenAt"),
    SEVERITY("severity"),
    CREATED_AT("createdAt");

    private final String apiName;

    SortField(String apiName) {
        this.apiName = apiName;
    }

    public String apiName() {
        return apiName;
    }

    /** Parses the API spelling (case-sensitive camelCase); returns {@code null} when unknown. */
    public static SortField fromApiName(String value) {
        for (SortField candidate : values()) {
            if (candidate.apiName.equals(value)) {
                return candidate;
            }
        }
        return null;
    }
}
