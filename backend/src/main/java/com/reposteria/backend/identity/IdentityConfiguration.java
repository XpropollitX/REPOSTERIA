package com.reposteria.backend.identity;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class IdentityConfiguration {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new PrehashedBcryptPasswordEncoder();
    }
}
