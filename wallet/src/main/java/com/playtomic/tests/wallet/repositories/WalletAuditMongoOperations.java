package com.playtomic.tests.wallet.repositories;

import com.mongodb.MongoCommandException;
import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.common.utils.UuidV7Generator;
import com.playtomic.tests.wallet.entities.WalletAuditAlertOutboxEntity;
import com.playtomic.tests.wallet.entities.WalletAuditScheduleEntity;
import com.playtomic.tests.wallet.entities.WalletEntity;
import com.playtomic.tests.wallet.entities.WalletLedgerEntity;
import com.playtomic.tests.wallet.enums.WalletAuditAlertType;
import com.playtomic.tests.wallet.models.AuditAlertClaim;
import lombok.RequiredArgsConstructor;
import org.bson.BsonTimestamp;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.ReactiveMongoOperations;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

import static org.springframework.data.domain.Sort.Direction.ASC;

/**
 * Claims audit work and persists checkpoints, discrepancy evidence and alert delivery state.
 */
@Repository
@RequiredArgsConstructor
public class WalletAuditMongoOperations {
    private static final String SNAPSHOT_TOO_OLD = "SnapshotTooOld";
    private static final String EXPIRED_REASON = "snapshot_too_old";
    private final ReactiveMongoOperations mongoOps;

    /**
     * Ensures the indexes used to claim cutoff audits and discrepancy alerts.
     */
    public Mono<String> indexes() {
        return mongoOps.indexOps(WalletLedgerEntity.class)
                .createIndex(new Index()
                        .on("walletId", ASC)
                        .on("sequence", ASC)
                        .unique())
                .then(mongoOps.indexOps(WalletAuditScheduleEntity.class)
                        .createIndex(new Index()
                                .on("blocked", ASC)
                                .on("nextCutoff", ASC)))
                .then(mongoOps.indexOps(WalletAuditAlertOutboxEntity.class)
                        .createIndex(new Index()
                                .on("publishedAt", ASC)
                                .on("availableAt", ASC)));
    }

    /**
     * Leases one due, unblocked audit period.
     */
    public Mono<WalletAuditScheduleEntity> claim(Instant now, Duration lease) {
        var query = Query.query(Criteria.where("blocked").is(false)
                        .and("nextCutoff").lte(now)
                        .and("availableAt").lte(now))
                .with(Sort.by("nextCutoff", "id"));
        return mongoOps.findAndModify(query,
                claimUpdate(now, lease),
                FindAndModifyOptions.options().returnNew(true),
                WalletAuditScheduleEntity.class);
    }

    /**
     * Reads the last logical tick before cutoff. Empty only when Mongo confirms history expired.
     */
    public Mono<WalletEntity> atCutoff(WalletAuditScheduleEntity claim) {
        var timestamp = new BsonTimestamp(Math.toIntExact(claim.getNextCutoff().getEpochSecond() - 1), -1);
        var command = new Document("find", "wallets")
                .append("filter", new Document("_id", claim.getId()))
                .append("limit", 1)
                .append("singleBatch", true)
                .append("maxTimeMS", 15000)
                .append("readConcern", new Document("level", "snapshot")
                        .append("atClusterTime", timestamp));
        return mongoOps.executeCommand(command)
                .onErrorResume(WalletAuditMongoOperations::snapshotExpired,
                        e -> Mono.empty()).handle((result, sink) -> {
                    var batch = result.get("cursor", Document.class)
                            .getList("firstBatch", Document.class);
                    if (batch.isEmpty()) {
                        sink.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Missing cut-off wallet snapshot"));
                        return;
                    }
                    sink.next(mongoOps.getConverter().read(WalletEntity.class, batch.getFirst()));
                });
    }

    /**
     * Streams postings in the interval (after, through] for this wallet.
     */
    public Flux<WalletLedgerEntity> postings(String walletId, long after, long through) {
        return mongoOps.find(Query.query(Criteria.where("walletId").is(walletId)
                        .and("sequence").gt(after).lte(through))
                .with(Sort.by("sequence")), WalletLedgerEntity.class);
    }

    /**
     * First write of the result transaction. A stale or replaced claim cannot produce any side effect.
     */
    public Mono<Boolean> fence(WalletAuditScheduleEntity claim, boolean matched, long sequence, BigDecimal balance, Instant now) {
        var next = new Update().unset("token")
                .set("blocked", !matched)
                .set("availableAt", now);
        if (matched) next.set("nextCutoff", claim.getNextCutoff().plus(Duration.ofDays(1)))
                .set("verifiedBalance", new Decimal128(balance))
                .set("verifiedSequence", sequence);
        return applyFence(claim, next, now);
    }

    /**
     * Called inside the result transaction. Only the claim winner can queue an incident.
     */
    public Mono<Boolean> blockExpiredSnapshot(WalletAuditScheduleEntity claim, Instant now) {
        var update = new Update().unset("token")
                .set("blocked", true)
                .set("blockedReason", EXPIRED_REASON)
                .set("availableAt", now);
        return applyFence(claim, update, now)
                .filter(Boolean::booleanValue)
                .flatMap(won -> {
                    var evidence = new Document("_id", UuidV7Generator.generate().toString())
                            .append("walletId", claim.getId())
                            .append("cutoffAt", Date.from(claim.getNextCutoff()))
                            .append("detectedAt", Date.from(now))
                            .append("result", EXPIRED_REASON);
                    return enqueue(evidence, WalletAuditAlertType.SNAPSHOT_EXPIRED, now).thenReturn(true);
                })
                .defaultIfEmpty(false);
    }

    /**
     * Records the audited balance and sequence without replacing the wallet's live balance.
     */
    public Mono<Void> checkpoint(WalletAuditScheduleEntity claim, long sequence, BigDecimal balance, Instant now) {
        return mongoOps.updateFirst(Query.query(Criteria.where("id").is(claim.getId())), new Update()
                        .set("auditedLedgerSequence", sequence)
                        .set("calculatedBalance", new Decimal128(balance))
                        .set("calculationTimestamp", now)
                        .set("cutoffAt", claim.getNextCutoff()), WalletEntity.class)
                .flatMap(r -> r.getMatchedCount() == 1
                        ? Mono.empty()
                        : Mono.error(new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, "Missing audit wallet")));
    }

    /**
     * Persists discrepancy evidence and queues its alert rather than repairing the live balance.
     */
    public Mono<Void> discrepancy(WalletAuditScheduleEntity claim, WalletEntity snapshot, BigDecimal calculated, boolean continuous, Instant now) {
        var eventId = UuidV7Generator.generate().toString();
        var evidence = new Document("_id", eventId)
                .append("walletId", claim.getId())
                .append("currency", claim.getCurrency())
                .append("persistedCurrency", snapshot.getCurrency())
                .append("cutoffAt", Date.from(claim.getNextCutoff()))
                .append("calculationTimestamp", Date.from(now))
                .append("ledgerSequence", snapshot.getLedgerSequence())
                .append("persistedBalance", new Decimal128(snapshot.getBalance()))
                .append("calculatedBalance", new Decimal128(calculated))
                .append("continuous", continuous).append("result", "balance_discrepancy");
        return enqueue(evidence, WalletAuditAlertType.DISCREPANCY, now);
    }

    /**
     * Leases an unpublished discrepancy alert for delivery.
     */
    public Mono<AuditAlertClaim> claimAlert(Instant now, Duration lease) {
        // Read BSON here: a missing eventType is legacy, but an explicit null is invalid.
        return mongoOps.findAndModify(Query.query(Criteria.where("publishedAt").isNull()
                                        .and("availableAt").lte(now))
                                .with(Sort.by("availableAt")), claimUpdate(now, lease),
                        FindAndModifyOptions.options().returnNew(true), Document.class, WalletAuditAlertOutboxEntity.COLLECTION)
                .map(row -> new AuditAlertClaim(row.getString("_id"),
                        row.getString("token"), WalletAuditAlertType.fromRow(row)));
    }

    /**
     * Returns false when a replacement owner or earlier acknowledgment invalidated the claim.
     */
    public Mono<Boolean> acknowledge(AuditAlertClaim claim) {
        return mongoOps.updateFirst(Query.query(Criteria.where("_id").is(claim.id())
                                .and("token").is(claim.token())),
                        new Update().currentDate("publishedAt")
                                .unset("token"), WalletAuditAlertOutboxEntity.class)
                .map(result -> result.getModifiedCount() == 1);
    }

    private static boolean snapshotExpired(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof MongoCommandException command
                    && SNAPSHOT_TOO_OLD.equals(command.getErrorCodeName()))
                return true;
        }
        return false;
    }

    private Mono<Boolean> applyFence(WalletAuditScheduleEntity claim, Update update, Instant now) {
        var criteria = Criteria.where("id").is(claim.getId())
                .and("token").is(claim.getToken())
                .and("nextCutoff").is(claim.getNextCutoff())
                .and("availableAt").gt(now);
        return mongoOps.updateFirst(Query.query(criteria), update, WalletAuditScheduleEntity.class)
                .map(r -> r.getModifiedCount() == 1);
    }

    private Mono<Void> enqueue(Document evidence, WalletAuditAlertType kind, Instant now) {
        var alert = WalletAuditAlertOutboxEntity.pending(evidence.getString("_id"), kind, now);
        return mongoOps.insert(evidence, "wallet_balance_audit")
                .then(mongoOps.insert(alert))
                .then();
    }

    private static Update claimUpdate(Instant now, Duration lease) {
        return new Update().set("availableAt", Date.from(now.plus(lease)))
                .set("token", UuidV7Generator.generate().toString());
    }
}