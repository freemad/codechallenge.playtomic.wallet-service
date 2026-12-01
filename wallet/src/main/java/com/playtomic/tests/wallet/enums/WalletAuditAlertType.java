package com.playtomic.tests.wallet.enums;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import org.bson.Document;

public enum WalletAuditAlertType {
    DISCREPANCY("WalletBalanceDiscrepancy"),
    SNAPSHOT_EXPIRED("AuditSnapshotExpired");

    public final String eventType;

    WalletAuditAlertType(String eventType) {
        this.eventType = eventType;
    }

    public static WalletAuditAlertType fromRow(Document row) {
        if (!row.containsKey("eventType")) return DISCREPANCY; // legacy outbox row
        for (var type : values()) if (type.eventType.equals(row.getString("eventType"))) return type;
        throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                "Unknown audit alert type: " + row.getString("eventType"));
    }
}
