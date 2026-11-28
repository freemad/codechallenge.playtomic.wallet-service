package com.playtomic.tests.wallet.services.entity;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.wallet.contracts.IWalletTransactions;
import com.playtomic.tests.wallet.entities.WalletAuditScheduleEntity;
import com.playtomic.tests.wallet.entities.WalletPostingEntity;
import com.playtomic.tests.wallet.repositories.WalletAuditMongoOperations;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import static com.playtomic.tests.wallet.observability.WalletLogEvent.AUDIT_DISCREPANCY;
import static com.playtomic.tests.wallet.observability.WalletLogEvent.AUDIT_SNAPSHOT_EXPIRED;

/** Compares a historical wallet snapshot with the ledger through the same sequence. */
@Service
@RequiredArgsConstructor
public class WalletBalanceAuditService {
    private final WalletAuditMongoOperations repository;
    private final IWalletTransactions transactions;

    /** Claims the next due wallet period and audits it if a claim is available. */
    public Mono<Boolean> auditNext(Duration lease) {
        return Mono.defer(() -> repository.claim(Instant.now(), lease)).flatMap(this::audit).defaultIfEmpty(false);
    }

    /** Compares the claimed cutoff snapshot with its ledger and records a checkpoint or discrepancy. */
    public Mono<Boolean> audit(WalletAuditScheduleEntity claim) {
        return repository.atCutoff(claim).flatMap(snapshot -> {
            long through = snapshot.getLedgerSequence() == null ? 0 : snapshot.getLedgerSequence();
            Total baseline = new Total(claim);
            return repository.postings(claim.getId(), baseline.sequence, through).reduce(baseline, Total::add).flatMap(total -> {
                boolean continuous = total.continuous && through == total.sequence;
                boolean matched = continuous && snapshot.getCurrency().equals(claim.getCurrency())
                        && total.balance.compareTo(snapshot.getBalance()) == 0;
                return transactions.execute(Mono.defer(() -> {
                    Instant now = Instant.now();
                    return repository.fence(claim, matched, through, total.balance, now).filter(Boolean::booleanValue).flatMap(won ->
                            (matched ? repository.checkpoint(claim, through, total.balance, now)
                                    : repository.discrepancy(claim, snapshot, total.balance, continuous, now)).thenReturn(true));
                })).doOnNext(won -> { if (!matched) AUDIT_DISCREPANCY.fields().log(); }).defaultIfEmpty(false);
            });
        }).switchIfEmpty(Mono.defer(() -> transactions.execute(Mono.defer(() -> repository.blockExpiredSnapshot(claim, Instant.now())))
                .doOnNext(won -> { if (won) AUDIT_SNAPSHOT_EXPIRED.fields().log(); })));
    }

    private static final class Total {
        private final String currency;
        private BigDecimal balance;
        private long sequence;
        private boolean continuous = true;
        Total(WalletAuditScheduleEntity schedule) {
            currency = schedule.getCurrency();
            boolean verified = schedule.getVerifiedSequence() != null;
            if (verified == (schedule.getVerifiedBalance() == null)) {
                throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                        "Wallet audit schedule has inconsistent verified state: " + schedule);
            }
            balance = verified ? schedule.getVerifiedBalance() : schedule.getOpeningBalance();
            sequence = verified ? schedule.getVerifiedSequence() : schedule.getOpeningSequence();
        }
        Total add(WalletPostingEntity posting) {
            continuous &= posting.getSequence() == sequence + 1 && currency.equals(posting.getCurrency());
            balance = balance.add(posting.getDelta());
            sequence = posting.getSequence();
            return this;
        }
    }
}