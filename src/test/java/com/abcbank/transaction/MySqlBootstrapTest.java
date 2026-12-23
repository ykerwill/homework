package com.abcbank.transaction;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;

import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.jdbc.JdbcConnection;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test")
class MySqlBootstrapTest {

    @Test
    void appliesPoolAndDriverTimeouts(@Autowired HikariDataSource pool) throws SQLException {
        assertThat(pool.getConnectionTimeout()).isEqualTo(3000);
        assertThat(pool.getValidationTimeout()).isEqualTo(1000);
        assertThat(pool.getInitializationFailTimeout()).isEqualTo(10000);
        try (Connection connection = pool.getConnection()) {
            JdbcConnection mysql = connection.unwrap(JdbcConnection.class);
            assertThat(mysql.getPropertySet().getIntegerProperty(PropertyKey.connectTimeout).getValue()).isEqualTo(2000);
            assertThat(mysql.getNetworkTimeout()).isEqualTo(3000);
        }
    }

    @Test
    void migratesSchemaAndUsesUtc(@Autowired Flyway flyway, @Autowired JdbcTemplate jdbc) {
        flyway.validate();
        assertThat(flyway.info().pending()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isEqualTo("+00:00");
        String keys = "SELECT CONCAT(table_name, '.', index_name, '.', column_name) " +
                "FROM information_schema.statistics WHERE table_schema = DATABASE() " +
                "AND table_name IN ('account_balance', 'transaction_detail') AND non_unique = 0";
        assertThat(jdbc.queryForList(keys, String.class)).containsExactlyInAnyOrder(
                "account_balance.PRIMARY.account_no",
                "transaction_detail.PRIMARY.id",
                "transaction_detail.uk_transaction_id.transaction_id");
    }

    @Test
    void reportsHealthyProbes(@LocalServerPort int port) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        for (String probe : new String[] {"liveness", "readiness"}) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://localhost:" + port + "/actuator/health/" + probe))
                    .timeout(Duration.ofSeconds(5))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(probe).isEqualTo(200);
            assertThat(response.body()).as(probe).isEqualTo("{\"status\":\"UP\"}");
        }
    }
}
