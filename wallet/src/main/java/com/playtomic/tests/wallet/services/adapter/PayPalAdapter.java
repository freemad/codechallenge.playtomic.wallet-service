package com.playtomic.tests.wallet.services.adapter;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.enums.PayPalOrderState;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.ExceptionNormalizer;
import com.playtomic.tests.wallet.dtos.FixtureWire.Amount;
import com.playtomic.tests.wallet.dtos.FixtureWire.Create;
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
import java.util.regex.Pattern;

/**
 * Creates and captures EUR orders with PayPal.
 */
@Service
@RequiredArgsConstructor
public final class PayPalAdapter implements IPaymentProviderAdapter {
    private static final String CURRENCY = "EUR";
    private static final BigDecimal AMOUNT_LIMIT = new BigDecimal("10000000000");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    public static final String UNPROCESSABLE_ENTITY = "UNPROCESSABLE_ENTITY";
    public static final String INSTRUMENT_DECLINED = "INSTRUMENT_DECLINED";
    public static final String CAPTURE = "CAPTURE";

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
                    || amount.stripTrailingZeros().scale() > 2) {
                return Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION,
                        "PayPal requires a positive EUR amount with at most two decimals"));
            }
            String value = amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
            var request = new Create(CAPTURE, List.of(new Unit(new Amount(CURRENCY, value))));
            return client.create(request).<PayPalOrder>handle((body, sink) -> {
                String id = body.id();
                if (!ID.matcher(id).matches() || !PayPalOrderState.APPROVED.wireValue().equals(body.status())) {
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
        if (order == null) {
            return Mono.error(() -> ExceptionNormalizer.normalize(new IllegalArgumentException("A PayPal order is required")));
        }
        return Mono.defer(() -> client.capture(order.getId()).<ProviderPaymentResult>handle((response, sink) -> {
            if (response.unprocessable()) {
                if (UNPROCESSABLE_ENTITY.equals(response.name()) && INSTRUMENT_DECLINED.equals(response.issue())) {
                    sink.next(ProviderPaymentResult.declined());
                    return;
                }
                sink.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                        "PayPal capture could not be confirmed"));
                return;
            }
            String id = response.captureId();
            if (!order.getId().equals(response.orderId())
                    || !PayPalOrderState.COMPLETED.wireValue().equals(response.status())
                    || !ID.matcher(id).matches()
                    || order.getId().equals(id)
                    || !PayPalOrderState.COMPLETED.wireValue().equals(response.captureStatus())
                    || !CURRENCY.equals(response.amount().currency())
                    || !order.getAmount().equals(response.amount().value())) {
                sink.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Invalid PayPal capture receipt"));
                return;
            }
            sink.next(ProviderPaymentResult.approved(id));
        })).onErrorMap(ExceptionNormalizer::normalize);
    }

}