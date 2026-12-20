package com.instanceguard.problemapi.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Bootstrap users inserted on first start when {@code auth.users} is empty. Values come from
 * {@code SEED_*_USERNAME}/{@code SEED_*_PASSWORD} environment variables; no default passwords
 * live in the repository. Validation is deferred to seeding time so an already-seeded deployment
 * can start without the variables present.
 */
@ConfigurationProperties(prefix = "app.seed")
public record SeedProperties(SeedUser admin, SeedUser viewer, SeedUser agent) {

    public record SeedUser(String username, String password) {
    }
}
