package com.playtomic.tests.wallet.services.client;

import com.playtomic.tests.common.utils.ExceptionNormalizer;
import com.playtomic.tests.wallet.configs.WalletPaymentProviderProps;
import com.playtomic.tests.wallet.dtos.FixtureWire.Envelope;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Objects;

import static com.playtomic.tests.wallet.constants.FixtureCaptureParam.*;
import static com.playtomic.tests.wallet.constants.RedsysParam.*;

/** Submits authorization envelopes to the configured Redsys endpoint. */
@Component
public final class RedsysClient {
    private final ProviderHttpClient http;
    private final WalletPaymentProviderProps.Provider settings;

    RedsysClient(@Qualifier("redsysWebClient") WebClient client, WalletPaymentProviderProps props) {
        this.settings = props.provider(WalletPaymentProviderProps.REDSYS);
        this.http = new ProviderHttpClient(client, settings.getRequestTimeout());
    }

    /** Posts the authorization envelope to the configured Redsys endpoint. */
    public Mono<Envelope> authorize(Envelope envelope) {
        return Mono.defer(() -> http.post(settings.getAuthorizationUri(), envelope, HttpStatus.OK, null))
                .map(response -> Objects.requireNonNull(response.getBody()))
                .map(body -> new Envelope(text(body, PARAMETERS), text(body, VERSION), text(body, SIGNATURE)))
                .onErrorMap(ExceptionNormalizer::normalize);
    }

    public Mono<String> capture(String order, String code) {
        var uri = org.springframework.web.util.UriComponentsBuilder.fromUri(settings.getAuthorizationUri())
                .pathSegment(CAPTURES).build().toUri();
        return http.post(uri, Map.of(CAPTURE_ORDER, order, CAPTURE_AUTHORIZATION, code), HttpStatus.CREATED, null)
                .map(response -> {
                    var body = Objects.requireNonNull(response.getBody());
                    String id = text(body, ID);
                    if (!order.equals(text(body, CAPTURE_ORDER)) || !CAPTURED.equals(text(body, STATUS))
                            || !ID_PATTERN.matcher(id).matches() || id.equals(order) || id.equals(code)) {
                        throw new IllegalStateException("Invalid Redsys capture receipt");
                    }
                    return id;
                });
    }

    public Mono<Void> refund(String captureId) {
        return http.refund(settings.getAuthorizationUri(), captureId);
    }

    private static String text(JsonNode body, String field) {
        var node = body.path(field);
        return node.isString() ? node.asString() : "";
    }
}