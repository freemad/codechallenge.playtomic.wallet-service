package com.playtomic.tests.wallet.services.entity;

import com.playtomic.tests.wallet.contracts.IWalletTransactions;
import com.playtomic.tests.wallet.entities.WalletAuditScheduleEntity;
import com.playtomic.tests.wallet.entities.WalletEntity;
import com.playtomic.tests.wallet.models.BalanceAuditTotal;
import com.playtomic.tests.wallet.repositories.WalletAuditMongoOperations;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;

import static com.playtomic.tests.wallet.observability.WalletLogEvent.AUDIT_DISCREPANCY;
import static com.playtomic.tests.wallet.observability.WalletLogEvent.AUDIT_SNAPSHOT_EXPIRED;

/**
 * Compares a historical wallet snapshot with the ledger through the same sequence.
 */
@Service
@RequiredArgsConstructor
public class WalletBalanceAuditService {
    private final WalletAuditMongoOperations repository;
    private final IWalletTransactions transactions;

    /**
     * Claims the next due wallet period and audits it if a claim is available.
     */
    public Mono<Boolean> auditNext(Duration lease) {
        return Mono.defer(() -> repository.claim(Instant.now(), lease))
                .flatMap(this::audit)
                .defaultIfEmpty(false);
    }

    /**
     * Compares the claimed cutoff snapshot with its ledger and records a checkpoint or discrepancy.
     */
    public Mono<Boolean> audit(WalletAuditScheduleEntity claim) {
        return repository.atCutoff(claim)
                .flatMap(snapshot -> compareLedger(claim, snapshot))
                .switchIfEmpty(Mono.defer(() -> recordExpiredSnapshot(claim)));
    }

    private Mono<Boolean> compareLedger(WalletAuditScheduleEntity claim, WalletEntity snapshot) {
        long through = snapshot.getLedgerSequence() == null ? 0 : snapshot.getLedgerSequence();
        var baseline = new BalanceAuditTotal(claim);
        return repository.postings(claim.getId(), baseline.getSequence(), through)
                .reduce(baseline, BalanceAuditTotal::add)
                .flatMap(total -> recordComparison(claim, snapshot, through, total));
    }

    private Mono<Boolean> recordComparison(WalletAuditScheduleEntity claim, WalletEntity snapshot,
                                           long through, BalanceAuditTotal total) {
        var balance = total.getBalance();
        boolean continuous = total.isContinuous() && through == total.getSequence();
        boolean matched = continuous && snapshot.getCurrency().equals(claim.getCurrency())
                && balance.compareTo(snapshot.getBalance()) == 0;
        return transactions.execute(Mono.defer(() -> {
            Instant now = Instant.now();
            return repository.fence(claim, matched, through, balance, now)
                    .filter(Boolean::booleanValue)
                    .flatMap(won -> matched ? repository.checkpoint(claim, through, balance, now).thenReturn(true)
                            : repository.discrepancy(claim, snapshot, balance, continuous, now).thenReturn(true));
        })).doOnNext(won -> {
            if (!matched) AUDIT_DISCREPANCY.fields().log();
        }).defaultIfEmpty(false);
    }

    private Mono<Boolean> recordExpiredSnapshot(WalletAuditScheduleEntity claim) {
        return transactions.execute(Mono.defer(() -> repository.blockExpiredSnapshot(claim, Instant.now())))
                .doOnNext(won -> {
                    if (won) AUDIT_SNAPSHOT_EXPIRED.fields().log();
                });
    }
}