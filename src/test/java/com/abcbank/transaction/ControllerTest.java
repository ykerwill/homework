package com.abcbank.transaction;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;

import com.abcbank.transaction.dto.TransferReceipt;
import com.abcbank.transaction.dto.TransferRequest;
import com.abcbank.transaction.enums.StatusCode;
import com.abcbank.transaction.exception.BankingException;
import com.abcbank.transaction.service.AccountService;
import com.abcbank.transaction.service.TransferService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.flyway.enabled=false")
class ControllerTest {

    private static final String BODY = "{\"transaction_id\":\"T1\",\"source_account_no\":\"001\","
            + "\"destination_account_no\":\"002\",\"currency_code\":\"CNY\",\"transaction_amount\":\"12.50\"}";
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @MockitoBean
    private DataSource dataSource;
    @MockitoBean
    private TransferService transfers;
    @MockitoBean
    private AccountService accountService;

    @Test
    void exposesPrometheusMetricsWithoutAccountIdentifiers() throws Exception {
        String account = "123456789012";
        when(accountService.getBalance(account)).thenReturn(BigDecimal.ONE);
        send("/accounts/" + account + "/balance", null);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/prometheus"))
                .timeout(Duration.ofSeconds(5)).build();
        HttpResponse<String> scrape = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains("http_server_requests_seconds_count", "/accounts/{accountNo}/balance")
                .doesNotContain(account, "controller-test");
    }

    @Test
    void listensOnLoopbackByDefault(@Autowired Environment environment) {
        assertThat(environment.getProperty("server.address")).isEqualTo("127.0.0.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12.50", "12", "true", "null", "[]", "\"0\"", "\"1.234\"", "\"1e2\"",
            "\"+1\"", "\"-1\"", "\"1.000\"", "\"3.\"", "\".25\"", "\" 1\"", "\"100000000000000000\""})
    void rejectsInvalidAmountBeforeTransfer(String amount) throws Exception {
        assertError(send("/transfers", BODY.replace("\"12.50\"", amount)), 400, "1001");
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transaction_datetime", "posting_datetime", "transaction_status", "status_code",
            "transaction_type_code", "channel_code", "transaction_id", "unknown"})
    void rejectsExtraAndDuplicateFields(String field) throws Exception {
        String input = BODY.replace("}", ",\"" + field + "\":\"client\"}");
        assertError(send("/transfers", input), 400, "1001");
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transaction_id", "source_account_no", "destination_account_no"})
    void rejectsIdentifiersThatCannotBeUsedInQueryPaths(String field) throws Exception {
        ObjectNode request = (ObjectNode) json.readTree(BODY);
        for (String invalid : new String[] {"TX/001", "..", "A?B", "A#B", "A%2FB"}) {
            request.put(field, invalid);
            assertError(send("/transfers", request.toString()), 400, "1001");
        }
        verifyNoInteractions(transfers);
    }

    @Test
    void preservesEveryCentAtTheDecimalLimit() throws Exception {
        String amount = "99999999999999999.99";
        TransferRequest request = json.readValue(BODY.replace("12.50", amount), TransferRequest.class);
        assertThat(request.getTransactionAmount()).isEqualTo(new BigDecimal(amount));
        assertThat(json.valueToTree(request).get("transaction_amount").stringValue()).isEqualTo(amount);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cny", "CN", "CNYX", "CN1", " CNY"})
    void rejectsMalformedCurrencyBeforePosting(String currency) throws Exception {
        assertError(send("/transfers", BODY.replace("CNY", currency)), 400, "1001");
        verifyNoInteractions(transfers);
    }

    @Test
    void rejectsNonJsonContentBeforeTransfer() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/transfers"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(BODY)).build();
        assertError(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()), 415, "1001");
        verifyNoInteractions(transfers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"transaction_id", "source_account_no", "destination_account_no",
            "currency_code", "transaction_amount"})
    void rejectsMissingOrBlankRequiredField(String field) throws Exception {
        ObjectNode request = (ObjectNode) json.readTree(BODY);
        request.remove(field);
        assertError(send("/transfers", request.toString()), 400, "1001");
        request.put(field, " ");
        assertError(send("/transfers", request.toString()), 400, "1001");
        verifyNoInteractions(transfers);
    }

    @Test
    void rejectsMissingMalformedOrAmbiguousInput() throws Exception {
        for (String input : new String[] {"", "{}", "{", BODY + "{}", BODY.replace("\"001\"", "1"),
                BODY.replace("\"002\"", "\"001\"")}) {
            assertError(send("/transfers", input), 400, "1001");
        }
        verifyNoInteractions(transfers);
    }

    @Test
    void formatsRealTimeBalanceWithTwoDecimals() throws Exception {
        when(accountService.getBalance("001")).thenReturn(new BigDecimal("15"));
        HttpResponse<String> response = send("/accounts/001/balance", null);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body())).isEqualTo(
                json.readTree("{\"status_code\":\"0000\",\"account_no\":\"001\",\"balance_amount\":\"15.00\"}"));
    }

    @Test
    void returnsOnlyPublicReceiptFieldsWithUtcTimes() throws Exception {
        TransferReceipt receipt = TransferReceipt.success("T1",
                Instant.parse("2026-01-01T10:00:00.123456Z"), Instant.parse("2026-01-01T10:00:00.126789Z"));
        when(transfers.transfer(any())).thenReturn(receipt);
        when(transfers.getReceipt("T1")).thenReturn(receipt);

        HttpResponse<String> response = send("/transfers", BODY);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body())).isEqualTo(json.readTree(
                "{\"status_code\":\"0000\",\"transaction_id\":\"T1\",\"transaction_status\":\"SUCCESS\","
                + "\"transaction_datetime\":\"2026-01-01T10:00:00.123456Z\","
                + "\"posting_datetime\":\"2026-01-01T10:00:00.126789Z\"}"));
        assertThat(send("/transfers/T1", null).body()).isEqualTo(response.body());
    }

    @Test
    void mapsBusinessRejectionEquallyOnBothRoutes() throws Exception {
        TransferReceipt receipt = TransferReceipt.rejected("T1", Instant.parse("2026-01-01T10:00:00Z"),
                StatusCode.INSUFFICIENT_FUNDS);
        when(transfers.transfer(any())).thenReturn(receipt);
        when(transfers.getReceipt("T1")).thenReturn(receipt);
        assertError(send("/transfers", BODY), 200, "2002");
        assertError(send("/transfers/T1", null), 200, "2002");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void keepsServiceFailuresDistinctAndPrivate(CapturedOutput output) throws Exception {
        when(transfers.transfer(any())).thenThrow(new BankingException(StatusCode.IDEMPOTENCY_CONFLICT))
                .thenThrow(new BankingException(StatusCode.TEMPORARILY_UNAVAILABLE,
                        new java.sql.SQLTransientConnectionException("private host")))
                .thenThrow(new IllegalStateException("sensitive details", new ArithmeticException("private amount")));
        when(transfers.getReceipt("T1")).thenThrow(new BankingException(StatusCode.RESULT_UNKNOWN));
        when(accountService.getAccountSummary("001")).thenThrow(new BankingException(StatusCode.ACCOUNT_UNAVAILABLE));
        assertError(send("/transfers", BODY), 409, "1003");
        assertError(send("/transfers", BODY), 503, "9001");
        assertError(send("/transfers", BODY), 500, "9999");
        assertError(send("/transfers/T1", null), 503, "9002");
        assertError(send("/accounts/001/summary", null), 200, "2001");
        assertThat(output.getAll()).contains("requestId=controller-test transactionId=T1",
                        "code=9001 reason=TEMPORARILY_UNAVAILABLE cause=java.sql.SQLTransientConnectionException",
                        "code=9999 exception=java.lang.IllegalStateException cause=java.lang.ArithmeticException origin=")
                .doesNotContain("private host", "sensitive details", "private amount", BODY);
    }

    private HttpResponse<String> send(String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(5)).header("X-Request-Id", "controller-test");
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        HttpResponse<String> result = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(result.headers().firstValue("X-Request-Id")).contains("controller-test");
        assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
        return result;
    }

    private void assertError(HttpResponse<String> result, int status, String code) {
        assertThat(result.statusCode()).as(result.body()).isEqualTo(status);
        assertThat(result.body()).isEqualTo("{\"status_code\":\"" + code + "\"}");
    }
}
