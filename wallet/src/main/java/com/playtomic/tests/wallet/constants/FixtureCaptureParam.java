package com.playtomic.tests.wallet.constants;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.regex.Pattern;

/** Wire values shared by the local PayPal and Redsys capture/refund fixtures. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FixtureCaptureParam {
    public static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    public static final String ID = "id";
    public static final String STATUS = "status";
    public static final String CAPTURES = "captures";
    public static final String REFUND = "refund";
    public static final String REFUNDED = "REFUNDED";
}

