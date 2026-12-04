package com.playtomic.tests.wallet.configs;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.regex.Pattern;

/** Local fixture identities: a shopper may debit one wallet; a returns operator may credit eligible purchases. */
@Component
@ConditionalOnProperty(name = PurchaseDemoAccess.ENABLED_PROPERTY, havingValue = "true")
public class PurchaseDemoAccess {
    private static final String PROPERTY_PREFIX = "wallet.purchase.http.";
    public static final String ENABLED_PROPERTY = PROPERTY_PREFIX + "enabled";
    private static final String WALLET_ID_PROPERTY = PROPERTY_PREFIX + "wallet-id";
    private static final String SPEND_TOKEN_PROPERTY = PROPERTY_PREFIX + "spend-token";
    private static final String REFUND_TOKEN_PROPERTY = PROPERTY_PREFIX + "refund-token";
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{32,128}");
    private static final String BEARER_PREFIX = "Bearer ";

    public enum Role { SHOPPER, RETURNS_OPERATOR }

    private final String walletId;
    private final String shopper;
    private final String returnsOperator;

    public PurchaseDemoAccess(Environment environment) {
        WalletTopUpHttpProps.requireApprovedExposure(environment);
        walletId = environment.getRequiredProperty(WALLET_ID_PROPERTY);
        Assert.hasText(walletId, "Demo wallet ID is required");
        shopper = token(environment, SPEND_TOKEN_PROPERTY);
        returnsOperator = token(environment, REFUND_TOKEN_PROPERTY);
        Assert.isTrue(!shopper.equals(returnsOperator), "Demo roles require distinct credentials");
    }

    private static String token(Environment environment, String property) {
        String value = environment.getRequiredProperty(property);
        Assert.isTrue(TOKEN_PATTERN.matcher(value).matches(), "Demo token must contain 32–128 URL-safe characters");
        return value;
    }

    public boolean permits(Role role, String wallet, List<String> authorization) {
        if (!walletId.equals(wallet) || authorization == null || authorization.size() != 1) return false;
        String expected = BEARER_PREFIX + (role == Role.SHOPPER ? shopper : returnsOperator);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), authorization.getFirst().getBytes(StandardCharsets.UTF_8));
    }
}