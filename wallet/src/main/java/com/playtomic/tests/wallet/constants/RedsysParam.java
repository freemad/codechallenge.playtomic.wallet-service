package com.playtomic.tests.wallet.constants;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Redsys authorization envelope and fixture capture protocol. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class RedsysParam {
    public static final String PARAMETERS = "Ds_MerchantParameters";
    public static final String VERSION = "Ds_SignatureVersion";
    public static final String SIGNATURE = "Ds_Signature";
    public static final String FIXTURE_VERSION = "SIMULATOR_ONLY";
    public static final String FIXTURE_SIGNATURE = "SIMULATOR_UNSIGNED";
    public static final int MAX_ENCODED_LENGTH = 4096;

    public static final String CURRENCY = "978";
    public static final String AUTHORIZATION = "0";
    public static final BigDecimal AMOUNT_LIMIT = new BigDecimal("10000000000");
    public static final int AMOUNT_SCALE = 2;
    public static final String ORDER_PREFIX = "0000";
    public static final int ORDER_SUFFIX_LENGTH = 8;
    public static final Pattern ORDER = Pattern.compile("[0-9]{4}[A-Za-z0-9]{0,8}");
    public static final Pattern AUTHORIZATION_CODE = Pattern.compile("[0-9a-f]{6}");

    public static final String DS_AUTHORISATION_CODE = "Ds_AuthorisationCode";
    public static final String DS_ORDER = "Ds_Order";
    public static final String DS_AMOUNT = "Ds_Amount";
    public static final String DS_CURRENCY = "Ds_Currency";
    public static final String DS_TRANSACTION_TYPE = "Ds_TransactionType";
    public static final String DS_RESPONSE = "Ds_Response";
    public static final String CAPTURE_ORDER = "order";
    public static final String CAPTURE_AUTHORIZATION = "authorization";
    public static final String CAPTURED = "CAPTURED";
}

