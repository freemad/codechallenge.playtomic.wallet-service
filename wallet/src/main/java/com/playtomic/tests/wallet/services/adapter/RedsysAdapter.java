package com.playtomic.tests.wallet.services.adapter;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.enums.RedsysAuthorizationState;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.ExceptionNormalizer;
import com.playtomic.tests.wallet.dtos.FixtureWire;
import com.playtomic.tests.wallet.dtos.FixtureWire.Envelope;
import com.playtomic.tests.wallet.models.CardChargeModel;
import com.playtomic.tests.wallet.models.PaymentReceiptModel;
import com.playtomic.tests.wallet.models.PaymentRefundModel;
import com.playtomic.tests.wallet.services.client.RedsysClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Base64;

import static com.playtomic.tests.wallet.constants.RedsysParam.*;

/** Authorizes EUR amounts using the unsigned Redsys test protocol. */
@Service
@RequiredArgsConstructor
public final class RedsysAdapter implements IPaymentProviderAdapter {
    private final RedsysClient client;
    private final JsonMapper json;

    /** Builds a Redsys authorization for the order and interprets the payment result. */
    @Override
    public Mono<PaymentReceiptModel> charge(CardChargeModel request) {
        return Mono.defer(() -> {
            String order = ORDER_PREFIX + java.util.UUID.randomUUID().toString().substring(0, ORDER_SUFFIX_LENGTH);
            return authorize(order, request.getAmount())
                    .flatMap(authorizationCode -> client.capture(order, authorizationCode))
                    .map(PaymentReceiptModel::new);
        }).onErrorMap(ExceptionNormalizer::normalize);
    }

    @Override
    public Mono<PaymentRefundModel> refund(PaymentRefundModel request) {
        return Mono.defer(() -> client.refund(request.getPaymentId()).thenReturn(request))
                .onErrorMap(ExceptionNormalizer::normalize);
    }

    private Mono<String> authorize(String order, BigDecimal amount) {
        return Mono.defer(() -> {
            if (order == null || !ORDER.matcher(order).matches()) {
                return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION, "Invalid Redsys order"));
            }
            if (amount == null
                    || amount.signum() <= 0
                    || amount.compareTo(AMOUNT_LIMIT) >= 0
                    || amount.stripTrailingZeros().scale() > AMOUNT_SCALE) {
                return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION,
                        "Redsys requires a positive EUR amount with at most two decimals"));
            }
            String minorUnits = amount.movePointRight(AMOUNT_SCALE).toBigIntegerExact().toString();
            var parameters = new FixtureWire.Authorization(order, minorUnits, CURRENCY, AUTHORIZATION);
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(parameters));
            return client.authorize(new Envelope(encoded, FIXTURE_VERSION, FIXTURE_SIGNATURE))
                    .map(this::decodeParameters)
                    .map(response -> confirmedAuthorizationCode(response, order, minorUnits));
        }).onErrorMap(ExceptionNormalizer::normalize);
    }

    private JsonNode decodeParameters(Envelope envelope) {
        String encoded = envelope.parameters();
        if (!FIXTURE_VERSION.equals(envelope.version())
                || !FIXTURE_SIGNATURE.equals(envelope.signature())
                || encoded.isEmpty()
                || encoded.length() > MAX_ENCODED_LENGTH) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid Redsys envelope");
        }
        JsonNode parameters;
        try {
            parameters = json.readTree(Base64.getUrlDecoder().decode(encoded));
        } catch (IllegalArgumentException | JacksonException error) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid Redsys parameters", error);
        }
        if (parameters == null || !parameters.isObject()) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid Redsys parameters");
        }
        return parameters;
    }

    private static String confirmedAuthorizationCode(JsonNode parameters, String order, String minorUnits) {
        if (!order.equals(text(parameters, DS_ORDER))
                || !minorUnits.equals(text(parameters, DS_AMOUNT))
                || !CURRENCY.equals(text(parameters, DS_CURRENCY))
                || !AUTHORIZATION.equals(text(parameters, DS_TRANSACTION_TYPE))) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                    "Redsys response does not match the request");
        }
        String code = text(parameters, DS_AUTHORISATION_CODE);
        String response = text(parameters, DS_RESPONSE);
        if (RedsysAuthorizationState.DECLINED.wireValue().equals(response) && !parameters.has(DS_AUTHORISATION_CODE)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST_EXCEPTION, "Redsys payment declined");
        }
        if (RedsysAuthorizationState.APPROVED.wireValue().equals(response) && AUTHORIZATION_CODE.matcher(code).matches()) {
            return code;
        }
        throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                "Redsys authorization could not be confirmed. Invalid Redsys response: " + response + " / " + code);
    }

    private static String text(JsonNode object, String field) {
        var value = object.path(field);
        return value.isString() ? value.asString() : "";
    }
}