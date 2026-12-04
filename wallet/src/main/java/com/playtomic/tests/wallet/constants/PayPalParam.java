package com.playtomic.tests.wallet.constants;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** PayPal order and capture protocol. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PayPalParam {
    public static final String CURRENCY = "EUR";
    public static final BigDecimal AMOUNT_LIMIT = new BigDecimal("10000000000");
    public static final int AMOUNT_SCALE = 2;
    public static final String CAPTURE = "CAPTURE";
    public static final String CAPTURE_PATH = "capture";
    public static final String UNPROCESSABLE_ENTITY = "UNPROCESSABLE_ENTITY";
    public static final String INSTRUMENT_DECLINED = "INSTRUMENT_DECLINED";
    public static final String PURCHASE_UNITS = "purchase_units";
    public static final String PAYMENTS = "payments";
    public static final String AMOUNT = "amount";
    public static final String CURRENCY_CODE = "currency_code";
    public static final String VALUE = "value";
    public static final String NAME = "name";
    public static final String DETAILS = "details";
    public static final String ISSUE = "issue";
}

