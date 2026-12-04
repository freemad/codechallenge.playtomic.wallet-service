package com.playtomic.tests.wallet.services.entity;

import com.mongodb.MongoWriteException;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.wallet.contracts.IWalletEntityService;
import com.playtomic.tests.wallet.entities.WalletOperationEntity;
import com.playtomic.tests.wallet.enums.WalletErrorCode;
import com.playtomic.tests.wallet.enums.WalletOperationMongoStatus;
import com.playtomic.tests.wallet.enums.WalletOperationMongoType;
import com.playtomic.tests.wallet.enums.WalletOperationStatus;
import com.playtomic.tests.wallet.mappers.WalletOperationEntityMapper;
import com.playtomic.tests.wallet.models.WalletOperationModel;
import com.playtomic.tests.wallet.repositories.IWalletOperationMongoOperations;
import com.playtomic.tests.wallet.repositories.WalletOperationRepository;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.bson.types.Decimal128;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static com.playtomic.tests.common.utils.ExceptionNormalizer.normalize;

/** Provides model-level access to wallet operation records. */
@Service
@RequiredArgsConstructor
public class WalletOperationEntityService implements IWalletEntityService<WalletOperationModel, WalletOperationEntity> {
    // The driver preserves the duplicate index name in errmsg, not as a structured keyPattern.
    private static final Pattern OPERATION_ID_DUPLICATE = Pattern.compile(
            "^E11000 duplicate key error collection: \\S+\\.wallet_operations index: _id_ dup key:");

    @Getter(onMethod_ = @Override)
    private final WalletOperationRepository repository;
    @Getter(onMethod_ = @Override)
    private final WalletOperationEntityMapper mapper;
    private final IWalletOperationMongoOperations mongoOperations;

    /** Makes the per-wallet capacity index ready outside the mutation transaction. */
    public Mono<String> ensureCapacityIndex() {
        return mongoOperations.ensureCapacityIndex();
    }

    /** Looks up the model for the supplied identifier. */
    @Override
    public Mono<WalletOperationModel> findById(String id) {
        return repository.findById(id).flatMap(this::mapOperation);
    }

    /** Exposes unsettled credit amounts. */
    public Flux<BigDecimal> unsettledCredits(String walletId) {
        return repository.findByWalletIdAndTypeAndStatusIn(walletId, WalletOperationMongoType.TOP_UP,
                List.of(WalletOperationMongoStatus.PENDING,
                        WalletOperationMongoStatus.REVIEW_REQUIRED,
                        WalletOperationMongoStatus.RECEIPT_RECORDED))
                .map(WalletOperationEntity::getAmount);
    }

    /** Attempts to reserve a new operation without overwriting another caller's reservation. */
    public Mono<WalletOperationModel> insertIfAbsent(WalletOperationModel request) {
        return Mono.defer(() -> {
            try {
                new Decimal128(request.getAmount()); // Reject values that the storage format would round.
            } catch (NumberFormatException cause) {
                return Mono.error(new BusinessException(WalletErrorCode.INVALID_REQUEST,
                        "Amount must be exactly representable as Decimal128", cause));
            }
            return getMonoEntityConverter().apply(request).flatMap(entity -> repository.insert(entity)
                            .onErrorMap(WalletOperationEntityService::isReservationCollision,
                                    cause -> new BusinessException(WalletErrorCode.RESERVATION_ALREADY_EXISTS, "", cause)))
                    .switchIfEmpty(Mono.error(() -> normalize(new IllegalStateException("Wallet operation was not inserted"))));
        }).flatMap(this::mapOperation);
    }

    private static boolean isReservationCollision(Throwable failure) {
        return failure instanceof DuplicateKeyException && failure.getCause() instanceof MongoWriteException write
                && write.getCode() == 11000 && OPERATION_ID_DUPLICATE.matcher(write.getError().getMessage()).lookingAt();
    }

    /** Moves a top-up to the next state only when its current state is expected. */
    public Mono<WalletOperationModel> transitionTopUp(String id, WalletOperationStatus next, WalletOperationStatus... expected) {
        return Mono.defer(() -> mongoOperations.transitionTopUp(id, mapper.toEntityStatus(next),
                        Arrays.stream(expected).map(mapper::toEntityStatus).toArray(WalletOperationMongoStatus[]::new)))
                .flatMap(this::mapOperation);
    }

    /** Records the final status and balance only if the expected state still matches. */
    public Mono<WalletOperationModel> finalizeOperation(String id, WalletOperationStatus expected, WalletOperationStatus next,
                                                         BigDecimal balance) {
        return Mono.defer(() -> mongoOperations.finalizeOperation(id, mapper.toEntityStatus(expected),
                        mapper.toEntityStatus(next), balance))
                .flatMap(this::mapOperation);
    }

    /** Ensures the index used to find operations eligible for reconciliation. */
    public Mono<String> ensureReconciliationIndex() {
        return mongoOperations.ensureReconciliationIndex()
                .switchIfEmpty(Mono.error(() -> normalize(new IllegalStateException("Reconciliation index was not created"))));
    }

    /** Selects a bounded batch of operations in the requested status at or before the cutoff. */
    public Flux<WalletOperationModel> reconciliationBatch(WalletOperationStatus status, Instant cutoff, int limit) {
        return repository.findByTypeAndStatusAndUpdatedAtLessThanEqualOrderByUpdatedAtAscIdAsc(
                        WalletOperationMongoType.TOP_UP, mapper.toEntityStatus(status), cutoff, PageRequest.ofSize(limit))
                .concatMap(this::mapOperation);
    }

    /** Postpones recovery of a recorded receipt only if the observed operation has not changed. */
    public Mono<Void> deferReceiptRecovery(WalletOperationModel operation) {
        return Mono.defer(() -> repository.deferReceiptRecovery(operation.getId(), operation.getUpdatedAt(), Instant.now()))
                .then();
    }

    public Mono<Void> deferReview(WalletOperationModel operation) {
        return repository.updateTimestampIfUnchanged(operation.getId(), WalletOperationMongoType.TOP_UP,
                WalletOperationMongoStatus.REVIEW_REQUIRED, operation.getUpdatedAt(), Instant.now()).then();
    }

    /** Called inside settlement: consume the return allowance, or report an ineligible purchase. */
    public Mono<Boolean> claimRefund(WalletOperationModel refund) {
        return repository.findById(refund.getPurchaseOperationId())
                .filter(p -> p.getType() == WalletOperationMongoType.SPEND && p.getStatus() == WalletOperationMongoStatus.SUCCEEDED
                        && refund.getWalletId().equals(p.getWalletId()) && refund.getCurrency().equals(p.getCurrency()))
                .flatMap(p -> {
                    var previous = p.getRefundedAmount();
                    var next = previous == null ? refund.getAmount() : previous.add(refund.getAmount());
                    if (next.compareTo(p.getAmount()) > 0) return Mono.just(false);
                    try {
                        return repository.advanceRefundedAmount(p.getId(), p.getType(), p.getStatus(),
                                previous == null ? null : new Decimal128(previous), new Decimal128(next))
                                .map(count -> count == 1L);
                    } catch (NumberFormatException inexact) {
                        return Mono.error(new BusinessException(WalletErrorCode.INVALID_REQUEST, "Refund total is not exactly representable", inexact));
                    }
                }).defaultIfEmpty(false);
    }

    private Mono<WalletOperationModel> mapOperation(WalletOperationEntity entity) {
        return getMonoModelConverter().apply(entity)
                .switchIfEmpty(Mono.error(() -> normalize(new IllegalStateException("Wallet operation could not be mapped"))));
    }
}