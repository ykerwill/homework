package com.abcbank.transaction;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "BALANCE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "BALANCE_REDIS_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/core_banking_test",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=6379", "spring.data.redis.database=15",
        "transaction.cache.ttl=5s"})
class TransferHttpIntegrationTest {

    private static final String SOURCE = UUID.randomUUID().toString().replace("-", "");
    private static final String DESTINATION = UUID.randomUUID().toString().replace("-", "");
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private ObjectMapper json;

    @Test
    void transfersOnceAndReturnsBothBalances() throws Exception {
        String id = UUID.randomUUID().toString();
        String rejectedId = UUID.randomUUID().toString();
        String sourceKey = "bal:" + SOURCE;
        String destinationKey = "bal:" + DESTINATION;
        String body = transferBody(id, SOURCE, DESTINATION, "12.50");
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("core_banking_test");
        assertThat(redis.hasKey(sourceKey)).isFalse();
        assertThat(redis.hasKey(destinationKey)).isFalse();
        jdbc.update("INSERT INTO account_balance (account_no,currency_code,account_status,balance_amount,updated_datetime)"
                + " VALUES (?, 'CNY','ACTIVE',100.00,NOW(6)), (?, 'CNY','ACTIVE',20.00,NOW(6))", SOURCE, DESTINATION);
        try {
            String account = "/accounts/" + SOURCE;
            JsonNode summary = send(account + "/summary", null, 200);
            assertThat(summary.size()).isEqualTo(6);
            assertThat(summary.get("status_code").stringValue()).isEqualTo("0000");
            assertThat(summary.get("balance_amount").stringValue()).isEqualTo("100.00");
            assertThat(summary.get("currency_code").stringValue()).isEqualTo("CNY");
            assertThat(summary.get("account_status").stringValue()).isEqualTo("ACTIVE");
            assertThat(summary.get("updated_datetime").stringValue()).endsWith("Z");
            assertThat(redis.hasKey(sourceKey)).isTrue();
            assertThat(send(account + "/summary", null, 200)).isEqualTo(summary);

            String destination = "/accounts/" + DESTINATION;
            JsonNode destinationSummary = send(destination + "/summary", null, 200);
            assertThat(destinationSummary.get("balance_amount").stringValue()).isEqualTo("20.00");
            assertThat(redis.hasKey(destinationKey)).isTrue();

            JsonNode receipt = send("/transfers", body, 200);
            assertThat(receipt.get("status_code").stringValue()).isEqualTo("0000");
            assertThat(receipt.get("transaction_id").stringValue()).isEqualTo(id);
            assertThat(receipt.get("transaction_status").stringValue()).isEqualTo("SUCCESS");
            assertThat(redis.hasKey(sourceKey)).isFalse();
            assertThat(redis.hasKey(destinationKey)).isFalse();
            assertThat(send(account + "/balance", null, 200).get("balance_amount").stringValue()).isEqualTo("87.50");
            assertThat(send("/transfers/" + id, null, 200)).isEqualTo(receipt);
            assertThat(send("/transfers", transferBody(id, SOURCE, DESTINATION, "12.5"), 200)).isEqualTo(receipt);
            assertThat(send("/transfers", transferBody(id, SOURCE, DESTINATION, "13.50"), 409))
                    .isEqualTo(json.readTree("{\"status_code\":\"1003\"}"));
            assertThat(send(account + "/summary", null, 200).get("balance_amount").stringValue()).isEqualTo("87.50");
            String rejected = transferBody(rejectedId, SOURCE, DESTINATION, "100.00");
            JsonNode insufficient = json.readTree("{\"status_code\":\"2002\"}");
            assertThat(send("/transfers", rejected, 200)).isEqualTo(insufficient);
            assertThat(send("/transfers/" + rejectedId, null, 200)).isEqualTo(insufficient);
            assertThat(send("/transfers", rejected, 200)).isEqualTo(insufficient);
            assertThat(jdbc.queryForObject("SELECT status_code FROM transaction_detail WHERE transaction_id=?",
                    String.class, rejectedId)).isEqualTo("INSUFFICIENT_FUNDS");
            assertThat(send(account + "/balance", null, 200).get("balance_amount").stringValue()).isEqualTo("87.50");
            assertThat(send(destination + "/balance", null, 200).get("balance_amount").stringValue()).isEqualTo("32.50");
            assertThat(jdbc.queryForObject("SELECT transaction_note FROM transaction_detail WHERE transaction_id=?",
                    String.class, id)).isEqualTo("六月房租");
        } finally {
            jdbc.update("DELETE FROM transaction_detail WHERE transaction_id IN (?,?)", id, rejectedId);
            jdbc.update("DELETE FROM account_balance WHERE account_no IN (?,?)", SOURCE, DESTINATION);
            redis.delete(sourceKey);
            redis.delete(destinationKey);
        }
    }

    private String transferBody(String id, String source, String destination, String amount) {
        return json.createObjectNode().put("transaction_id", id)
                .put("source_account_no", source).put("destination_account_no", destination)
                .put("currency_code", "CNY").put("transaction_amount", amount)
                .put("transaction_note", " 六月房租 ").toString();
    }

    private JsonNode send(String path, String body, int status) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(8));
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        HttpResponse<String> result = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(result.headers().firstValue("X-Request-Id")).isPresent();
        assertThat(result.statusCode()).as(result.body()).isEqualTo(status);
        return json.readTree(result.body());
    }
}
