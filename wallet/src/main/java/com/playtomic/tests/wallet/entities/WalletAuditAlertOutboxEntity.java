package com.playtomic.tests.wallet.entities;

import com.playtomic.tests.common.contracts.models.IEntity;
import com.playtomic.tests.wallet.enums.WalletAuditAlertType;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.Value;
import lombok.experimental.Accessors;
import lombok.experimental.NonFinal;
import org.springframework.data.annotation.Transient;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.MongoId;

import java.io.Serial;
import java.time.Instant;

/** Delivery state for one audit alert. Its ID also identifies the evidence record. */
@Value
@RequiredArgsConstructor
@Document(WalletAuditAlertOutboxEntity.COLLECTION)
public class WalletAuditAlertOutboxEntity implements IEntity<String> {
    public static final String COLLECTION = "wallet_audit_alert_outbox";
    @Serial
    private static final long serialVersionUID = 1L;

    @MongoId String id;
    String eventType;
    Instant availableAt;
    String token;
    Instant publishedAt;

    @Transient @NonFinal @Setter @Accessors(chain = false)
    @EqualsAndHashCode.Exclude @ToString.Exclude
    boolean newRecord;

    public static WalletAuditAlertOutboxEntity pending(String evidenceId, WalletAuditAlertType type, Instant now) {
        return new WalletAuditAlertOutboxEntity(evidenceId, type.eventType, now, null, null);
    }
}

