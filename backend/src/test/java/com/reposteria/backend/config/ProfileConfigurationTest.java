package com.reposteria.backend.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

class ProfileConfigurationTest {

    @Test
    void localProfileUsesEnvironmentBackedPostgresAndUpdateOnlyLocally() throws IOException {
        Properties properties = load("application-local.properties");

        assertEquals(
                "${DB_URL:jdbc:postgresql://localhost:5432/reposteria}",
                properties.getProperty("spring.datasource.url"));
        assertEquals("${DB_USERNAME:postgres}", properties.getProperty("spring.datasource.username"));
        assertEquals("${DB_PASSWORD}", properties.getProperty("spring.datasource.password"));
        assertEquals("update", properties.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("true", properties.getProperty("spring.flyway.enabled"));
    }

    @Test
    void productionUsesFlywayValidationAndLimitedHealthExposure() throws IOException {
        Properties properties = load("application-prod.properties");

        assertEquals("validate", properties.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("true", properties.getProperty("spring.flyway.enabled"));
        assertEquals("health", properties.getProperty("management.endpoints.web.exposure.include"));
        assertEquals("never", properties.getProperty("management.endpoint.health.show-details"));
        assertTrue(properties.getProperty("spring.datasource.password").contains("DB_PASSWORD"));
    }

    @Test
    void testProfileUsesSeparateDatabaseNameAndFlyway() throws IOException {
        Properties properties = load("application-test.properties");

        assertTrue(properties.getProperty("spring.datasource.url").contains("reposteria_test"));
        assertEquals("validate", properties.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("true", properties.getProperty("spring.flyway.enabled"));
    }

    private Properties load(String name) throws IOException {
        return PropertiesLoaderUtils.loadProperties(new ClassPathResource(name));
    }
}
