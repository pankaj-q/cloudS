package com.instanceguard.problemapi.auth;

import com.instanceguard.problemapi.config.SeedProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Runs the idempotent bootstrap-user seeding before the application starts serving traffic. */
@Component
public class UserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(UserSeeder.class);

    private final UserSeedService seedService;
    private final SeedProperties properties;

    public UserSeeder(UserSeedService seedService, SeedProperties properties) {
        this.seedService = seedService;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        int inserted = seedService.seedIfEmpty(properties);
        if (inserted > 0) {
            log.info("Bootstrap user seeding completed ({} inserted)", inserted);
        }
    }
}
