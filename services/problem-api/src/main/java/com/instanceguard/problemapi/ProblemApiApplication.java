package com.instanceguard.problemapi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ProblemApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProblemApiApplication.class, args);
    }
}
