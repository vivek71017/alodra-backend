package com.alodra;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AlodraApplication {
    public static void main(String[] args) {
        SpringApplication.run(AlodraApplication.class, args);
    }
}
