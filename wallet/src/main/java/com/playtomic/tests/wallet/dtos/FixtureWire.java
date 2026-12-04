package com.playtomic.tests.wallet.dtos;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.playtomic.tests.wallet.constants.PayPalParam;
import com.playtomic.tests.wallet.constants.RedsysParam;
import java.util.List;

/** Wire values for the PayPal and unsigned Redsys fixtures; never wallet operations. */
public interface FixtureWire {
    /** PayPal monetary amount in major units. */
    record Amount(@JsonProperty(PayPalParam.CURRENCY_CODE) String currency, String value) {}
    /** One purchase unit requested from the fixture. */
    record Unit(Amount amount) {}
    /** Order creation request. */
    record Create(String intent, @JsonProperty(PayPalParam.PURCHASE_UNITS) List<Unit> units) {}
    /** Order identity and approval state returned at creation. */
    record Created(String id, String status) {}
    /** Capture response projected from the one supported purchase unit. */
    record Capture(boolean unprocessable, String name, String issue, String orderId, String status,
                   String captureId, String captureStatus, Amount amount) {}
    /** Unsigned Redsys transport envelope. */
    record Envelope(@JsonProperty(RedsysParam.PARAMETERS) String parameters, @JsonProperty(RedsysParam.VERSION) String version,
                    @JsonProperty(RedsysParam.SIGNATURE) String signature) {}
    /** Redsys authorization request, before encoding. */
    record Authorization(@JsonProperty("DS_MERCHANT_ORDER") String order, @JsonProperty("DS_MERCHANT_AMOUNT") String amount,
                         @JsonProperty("DS_MERCHANT_CURRENCY") String currency, @JsonProperty("DS_MERCHANT_TRANSACTIONTYPE") String type) {}
}