package com.playtomic.tests.wallet.services.client;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.ExceptionNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;

@RequiredArgsConstructor
final class ProviderHttpClient {
    private final WebClient client;
    private final Duration requestTimeout;

    Mono<ResponseEntity<JsonNode>> post(URI uri, Object body, HttpStatus expected, HttpStatus alternate) {
        return Mono.defer(() -> {
                    var request = client.post()
                            .uri(uri).accept(MediaType.APPLICATION_JSON);
                    return (body == null
                            ? request
                            : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body))
                            .exchangeToMono(response -> {
                                var status = response.statusCode();
                                if (!status.equals(expected) && !status.equals(alternate)) {
                                    return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                                            "Payment provider returned HTTP " + status.value()));
                                }
                                return response.bodyToMono(JsonNode.class)
                                        .switchIfEmpty(Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                                                "Missing payment provider response")))
                                        .map(payload -> ResponseEntity.status(status).body(payload));
                            });
                })
                .timeout(requestTimeout)
                .onErrorMap(Exception.class, error -> ExceptionNormalizer.normalize(error,
                        CommonErrorCode.EXTERNAL_SERVICE_EXCEPTION, "Payment provider response could not be confirmed"));
    }

    Mono<Void> refund(URI endpoint, String paymentId) {
        return Mono.defer(() -> {
            if (paymentId == null || !paymentId.matches("[A-Za-z0-9_-]{1,128}")) {
                return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION, "Invalid capture ID"));
            }
            var uri = UriComponentsBuilder.fromUri(endpoint).pathSegment("captures", paymentId, "refund").build().toUri();
            return post(uri, null, HttpStatus.OK, null).mapNotNull(ResponseEntity::getBody).flatMap(body ->
                    paymentId.equals(body.path("id").asString()) && "REFUNDED".equals(body.path("status").asString())
                            ? Mono.<Void>empty() : Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                            "Invalid refund confirmation")));
        });
    }
}