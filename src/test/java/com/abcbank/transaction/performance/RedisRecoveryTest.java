package com.abcbank.transaction.performance;

import java.io.IOException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "BALANCE_REDIS_TEST", matches = "true")
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.database=15", "transaction.cache.ttl=5s"})
class RedisRecoveryTest {
    private static RedisRecoveryProbe.RedisGate gate;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws IOException {
        gate = new RedisRecoveryProbe.RedisGate("127.0.0.1");
        properties.add("spring.data.redis.port", gate::port);
    }

    @AfterAll
    static void shutdown() throws IOException {
        if (gate != null) gate.close();
    }

    @Test
    void commitsDuringDisconnectionAndRefillsOnRecovery(@Autowired ConfigurableApplicationContext app) throws Exception {
        RedisRecoveryProbe.verify(app, gate);
    }
}
