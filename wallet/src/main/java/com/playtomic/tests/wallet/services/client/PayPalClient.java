package com.playtomic.tests.wallet.services.client;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.ExceptionNormalizer;
import com.playtomic.tests.wallet.configs.WalletPaymentProviderProps;
import com.playtomic.tests.wallet.dtos.FixtureWire.Amount;
import com.playtomic.tests.wallet.dtos.FixtureWire.Capture;
import com.playtomic.tests.wallet.dtos.FixtureWire.Create;
import com.playtomic.tests.wallet.dtos.FixtureWire.Created;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;

import static com.playtomic.tests.wallet.constants.FixtureCaptureParam.*;
import static com.playtomic.tests.wallet.constants.PayPalParam.*;

/**
 * Creates and captures orders through the configured PayPal endpoints.
 */
@Component
public final class PayPalClient {
    private final ProviderHttpClient http;
    private final WalletPaymentProviderProps.Provider settings;

    PayPalClient(@Qualifier("paypalWebClient") WebClient client, WalletPaymentProviderProps props) {
        this.settings = props.provider(WalletPaymentProviderProps.PAYPAL);
        this.http = new ProviderHttpClient(client, settings.getRequestTimeout());
    }

    /**
     * Submits an order to the configured PayPal orders endpoint.
     */
    public Mono<Created> create(Create request) {
        return Mono.defer(() -> http.post(settings.getOrdersUri(), request, HttpStatus.CREATED, null))
                .mapNotNull(ResponseEntity::getBody)
                .map(body -> new Created(text(body, ID), text(body, STATUS)))
                .onErrorMap(ExceptionNormalizer::normalize);
    }

    /**
     * Requests capture of the identified PayPal order.
     */
    public Mono<Capture> capture(String orderId) {
        return Mono.defer(() -> captureValidated(orderId)).onErrorMap(ExceptionNormalizer::normalize);
    }

    /**
     * Requests refund of the identified PayPal capture.
     */
    public Mono<Void> refund(String captureId) {
        return http.refund(settings.getOrdersUri(), captureId);
    }

    private Mono<Capture> captureValidated(String orderId) {
        if (orderId == null || orderId.isBlank() || ".".equals(orderId) || "..".equals(orderId)) {
            return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid PayPal order ID"));
        }
        var uri = UriComponentsBuilder.fromUri(settings.getOrdersUri())
                .pathSegment(UriUtils.encodePathSegment(orderId, StandardCharsets.UTF_8), CAPTURE_PATH)
                .build(true).toUri();
        return http.post(uri, null, HttpStatus.CREATED, HttpStatus.UNPROCESSABLE_CONTENT)
                .map(PayPalClient::decodeCapture);
    }

    private static Capture decodeCapture(ResponseEntity<JsonNode> response) {
        var body = response.getBody();
        if (body == null) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Missing payment provider response");
        }
        var units = body.path(PURCHASE_UNITS);
        var captures = units.path(0).path(PAYMENTS).path(CAPTURES);
        boolean rejected = response.getStatusCode().equals(HttpStatus.UNPROCESSABLE_CONTENT);
        if (!rejected && (!units.isArray() || units.size() != 1 || !captures.isArray() || captures.size() != 1)) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid PayPal capture receipt");
        }
        var capture = captures.path(0);
        var amount = capture.path(AMOUNT);
        return new Capture(rejected, text(body, NAME), text(body.path(DETAILS).path(0), ISSUE),
                text(body, ID), text(body, STATUS), text(capture, ID), text(capture, STATUS),
                new Amount(text(amount, CURRENCY_CODE), text(amount, VALUE)));
    }

    private static String text(JsonNode object, String field) {
        var node = object.path(field);
        return node.isString() ? node.asString() : "";
    }
}