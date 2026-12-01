package com.playtomic.tests.wallet.models;

import com.playtomic.tests.wallet.enums.WalletAuditAlertType;

/**
 * Identity, ownership fence and routing information for an audit notification.
 */
public record AuditAlertClaim(String id, String token, WalletAuditAlertType alertType) {
}
