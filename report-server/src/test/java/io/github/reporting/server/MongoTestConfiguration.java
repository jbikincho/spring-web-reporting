package io.github.reporting.server;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mongodb.MongoDBContainer;

/** Starts a real MongoDB for integration tests. Keep the version equal to docker-compose.yml. */
@TestConfiguration(proxyBeanMethods = false)
public class MongoTestConfiguration {

    @Bean
    @ServiceConnection
    MongoDBContainer mongoContainer() {
        return new MongoDBContainer("mongo:8.0.40");
    }
}
