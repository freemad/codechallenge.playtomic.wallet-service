package com.playtomic.tests.simulator;

import com.playtomic.tests.simulator.configs.SimulatorProps;
import com.playtomic.tests.simulator.controllers.PayPalSimulationController;
import com.playtomic.tests.simulator.controllers.RedsysSimulationController;
import com.playtomic.tests.simulator.enums.SimulationScenario;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AdditionalProviderSimulationTest {

    private static final String PAYPAL = "/v1/paypal-simulator/v2/checkout/orders";
    private static final String REDSYS = "/v1/redsys-simulator/sis/rest/trataPeticion";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ORDER = """
            {"intent":"CAPTURE","purchase_units":[{"amount":{"currency_code":"EUR","value":"15.25"}}]}
            """;
    private static final String MERCHANT_PARAMETERS = """
            {"DS_MERCHANT_ORDER":"1234TEST","DS_MERCHANT_AMOUNT":"1525",
             "DS_MERCHANT_CURRENCY":"978","DS_MERCHANT_TRANSACTIONTYPE":"0"}
            """;

    @Test
    void successReturnsProviderReceiptsAndRejectsInvalidRequests() throws Exception {
        try (var app = start("SUCCESS"); var client = HttpClient.newHttpClient()) {
            int port = port(app);
            assertThat(post(client, port, PAYPAL, ORDER.replace("\"15.25\"", "15.25")).statusCode()).isEqualTo(400);
            assertThat(post(client, port, PAYPAL, ORDER.replace("15.25", "15.251")).statusCode()).isEqualTo(400);
            var order = post(client, port, PAYPAL, ORDER);
            assertThat(order.statusCode()).isEqualTo(201);
            assertThat(JSON.readTree(order.body()).path("status").asString()).isEqualTo("APPROVED");
            String orderId = JSON.readTree(order.body()).path("id").asString();
            assertThat(UUID.fromString(orderId).version()).isEqualTo(7);
            var capture = post(client, port, PAYPAL + "/" + orderId + "/capture", "");
            assertThat(capture.statusCode()).isEqualTo(201);
            var receipt = JSON.readTree(capture.body());
            assertThat(receipt.path("id").asString()).isEqualTo(orderId);
            assertThat(receipt.path("status").asString()).isEqualTo("COMPLETED");
            var payment = receipt.path("purchase_units").path(0).path("payments").path("captures").path(0);
            assertThat(UUID.fromString(payment.path("id").asString()).version()).isEqualTo(7);
            assertThat(payment.path("amount").path("currency_code").asString()).isEqualTo("EUR");
            assertThat(payment.path("amount").path("value").asString()).isEqualTo("15.25");
            verifyRefund(client, port, PAYPAL, payment.path("id").asString(), orderId);
            // ...existing code...
            assertThat(parameters.path("Ds_AuthorisationCode").asString()).hasSize(6);
            String code = parameters.path("Ds_AuthorisationCode").asString();
            String captureRequest = JSON.writeValueAsString(Map.of("order", "1234TEST", "authorization", code));
            assertThat(post(client, port, REDSYS + "/captures", captureRequest.replace(code, "wrong")).statusCode()).isEqualTo(409);
            var collected = post(client, port, REDSYS + "/captures", captureRequest);
            assertThat(collected.statusCode()).isEqualTo(201);
            assertThat(post(client, port, REDSYS + "/captures", captureRequest).statusCode()).isEqualTo(409);
            verifyRefund(client, port, REDSYS, JSON.readTree(collected.body()).path("id").asString(), code);
            // ...existing code...
    private static void verifyRefund(HttpClient client, int port, String base, String receipt, String wrongId) throws Exception {
        String path = base + "/captures/" + receipt + "/refund";
        assertThat(post(client, port, base + "/captures/" + wrongId + "/refund", "").statusCode()).isEqualTo(404);
        var refund = post(client, port, path, "");
        assertThat(refund.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(refund.body()).path("id").asString()).isEqualTo(receipt);
        assertThat(JSON.readTree(refund.body()).path("status").asString()).isEqualTo("REFUNDED");
        assertThat(post(client, port, path, "").statusCode()).isEqualTo(404);
    }
    // ...existing code...
