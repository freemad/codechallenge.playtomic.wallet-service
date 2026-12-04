package com.playtomic.tests.wallet.services.adapter;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.enums.PayPalOrderState;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.ExceptionNormalizer;
import com.playtomic.tests.wallet.dtos.FixtureWire.Amount;
import com.playtomic.tests.wallet.dtos.FixtureWire.Create;
import com.playtomic.tests.wallet.dtos.FixtureWire.Capture;
import com.playtomic.tests.wallet.dtos.FixtureWire.Unit;
import com.playtomic.tests.wallet.models.CardChargeModel;
import com.playtomic.tests.wallet.models.PayPalOrder;
import com.playtomic.tests.wallet.models.PaymentReceiptModel;
import com.playtomic.tests.wallet.models.PaymentRefundModel;
import com.playtomic.tests.wallet.models.ProviderPaymentResult;
import com.playtomic.tests.wallet.services.client.PayPalClient;
import lombok.*;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static com.playtomic.tests.wallet.constants.FixtureCaptureParam.ID_PATTERN;
import static com.playtomic.tests.wallet.constants.PayPalParam.*;

/**
 * Creates and captures EUR orders with PayPal.
 */
@Service
@RequiredArgsConstructor
public final class PayPalAdapter implements IPaymentProviderAdapter {
    private final PayPalClient client;

    @Override
    public Mono<PaymentReceiptModel> charge(CardChargeModel request) {
        return Mono.defer(() -> createOrder(request.getAmount()).flatMap(this::captureOrder))
                .map(result -> new PaymentReceiptModel(result.getReceiptId().orElseThrow(() ->
                        new BusinessException(CommonErrorCode.BAD_REQUEST_EXCEPTION, "PayPal payment declined"))))
                .onErrorMap(ExceptionNormalizer::normalize);
    }

    @Override
    public Mono<PaymentRefundModel> refund(PaymentRefundModel request) {
        return Mono.defer(() -> client.refund(request.getPaymentId()).thenReturn(request))
                .onErrorMap(ExceptionNormalizer::normalize);
    }

    /**
     * Creates a PayPal fixture order for the requested amount without capturing payment.
     */
    private Mono<PayPalOrder> createOrder(BigDecimal amount) {
        return Mono.defer(() -> {
            if (amount == null || amount.signum() <= 0
                    || amount.compareTo(AMOUNT_LIMIT) >= 0
                    || amount.stripTrailingZeros().scale() > AMOUNT_SCALE) {
                return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION,
                        "PayPal requires a positive EUR amount with at most two decimals"));
            }
            String value = amount.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY).toPlainString();
            var request = new Create(CAPTURE, List.of(new Unit(new Amount(CURRENCY, value))));
            return client.create(request).<PayPalOrder>handle((body, sink) -> {
                String id = body.id();
                if (!ID_PATTERN.matcher(id).matches() || !PayPalOrderState.APPROVED.wireValue().equals(body.status())) {
                    sink.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION,
                            "Invalid PayPal order response"));
                    return;
                }
                sink.next(new PayPalOrder(id, value));
            });
        }).onErrorMap(ExceptionNormalizer::normalize);
    }

    /**
     * Captures the previously created PayPal order and interprets the provider result.
     */
    private Mono<ProviderPaymentResult> captureOrder(PayPalOrder order) {
        return client.capture(order.getId()).map(response -> classifyCapture(order, response));
    }

    private static ProviderPaymentResult classifyCapture(PayPalOrder order, Capture response) {
        if (response.unprocessable()) {
            if (UNPROCESSABLE_ENTITY.equals(response.name()) && INSTRUMENT_DECLINED.equals(response.issue())) {
                return ProviderPaymentResult.declined();
            }
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "PayPal capture could not be confirmed");
        }
        String id = response.captureId();
        if (!order.getId().equals(response.orderId())
                || !PayPalOrderState.COMPLETED.wireValue().equals(response.status())
                || !ID_PATTERN.matcher(id).matches()
                || order.getId().equals(id)
                || !PayPalOrderState.COMPLETED.wireValue().equals(response.captureStatus())
                || !CURRENCY.equals(response.amount().currency())
                || !order.getAmount().equals(response.amount().value())) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid PayPal capture receipt");
        }
        return ProviderPaymentResult.approved(id);
    }
}