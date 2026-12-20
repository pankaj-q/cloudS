package com.instanceguard.detector.config;

import com.instanceguard.detector.rules.SlidingWindowCounter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class WindowConfig {

    @Bean
    public SlidingWindowCounter bruteForceWindowCounter(DetectorProperties properties) {
        return new SlidingWindowCounter(properties.bruteForceWindow(), properties.bruteForceMaxKeys());
    }
}
