package com.instanceguard.problemapi.web.dto;

import com.instanceguard.contracts.security.UserRole;

import java.util.UUID;

/** Identity carried by the caller's verified JWT. */
public record MeResponse(UUID id, String username, UserRole role) {
}
