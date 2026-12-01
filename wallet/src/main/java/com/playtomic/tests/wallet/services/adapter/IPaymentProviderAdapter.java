package com.playtomic.tests.wallet.services.adapter;

import com.playtomic.tests.wallet.models.CardChargeModel;
import com.playtomic.tests.wallet.models.PaymentReceiptModel;
import com.playtomic.tests.wallet.models.PaymentRefundModel;
import reactor.core.publisher.Mono;

/** Wallet-facing strategy shared by every payment provider. */
public interface IPaymentProviderAdapter {
    /** Emits a receipt only after the provider confirms collection. */
    Mono<PaymentReceiptModel> charge(CardChargeModel request);

    /** Emits the original payment reference only after the provider confirms its full refund. */
    Mono<PaymentRefundModel> refund(PaymentRefundModel request);
}