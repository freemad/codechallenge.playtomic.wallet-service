package com.playtomic.tests.wallet.controllers;

import com.playtomic.tests.common.dtos.ResponseDtoV1;
import com.playtomic.tests.common.models.Error;
import com.playtomic.tests.common.models.Outcome;
import com.playtomic.tests.wallet.configs.PurchaseDemoAccess;
import com.playtomic.tests.wallet.dtos.WalletPurchaseAmountDtoV1;
import com.playtomic.tests.wallet.enums.WalletErrorCode;
import com.playtomic.tests.wallet.mappers.WalletPurchaseResultMapperV1;
import com.playtomic.tests.wallet.models.WalletOperationModel;
import com.playtomic.tests.wallet.services.WalletMutationService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.function.Supplier;

/** Opt-in local demo. The path supplies the business identity for every attempt, including retries. */
@RestController
@ConditionalOnProperty(name = PurchaseDemoAccess.ENABLED_PROPERTY, havingValue = "true")
@RequestMapping(path = "/api/v1/wallets/{wallet}/purchases", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class WalletPurchaseControllerV1 {
    private final PurchaseDemoAccess access;
    private final WalletMutationService mutations;
    private final WalletPurchaseResultMapperV1 mapper;

    @PutMapping(path = "/{purchase}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<ResponseDtoV1>> purchase(@PathVariable String wallet, @PathVariable String purchase,
            @RequestBody WalletPurchaseAmountDtoV1 body, ServerWebExchange exchange) {
        return authorized(PurchaseDemoAccess.Role.SHOPPER, wallet, exchange,
                () -> mutations.spend(wallet, purchase, body.getAmount(), body.getCurrency()));
    }

    @PutMapping(path = "/{purchase}/refunds/{refund}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<ResponseDtoV1>> refund(@PathVariable String wallet, @PathVariable String purchase,
            @PathVariable String refund, @RequestBody WalletPurchaseAmountDtoV1 body, ServerWebExchange exchange) {
        return authorized(PurchaseDemoAccess.Role.RETURNS_OPERATOR, wallet, exchange,
                () -> mutations.refundPurchase(wallet, purchase, refund, body.getAmount(), body.getCurrency()));
    }

    private Mono<ResponseEntity<ResponseDtoV1>> authorized(PurchaseDemoAccess.Role role, String wallet, ServerWebExchange exchange,
            Supplier<Mono<Outcome<WalletOperationModel, Error>>> action) {
        var request = exchange.getRequest();
        if (!access.permits(role, wallet, request.getHeaders().get(HttpHeaders.AUTHORIZATION))) {
            return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore()).build());
        }
        return action.get().map(outcome -> WalletHttpResponses.toResponse(outcome, request.getId(), mapper::toDto,
                status(outcome), CacheControl.noStore()));
    }

    private static HttpStatus status(Outcome<WalletOperationModel, Error> outcome) {
        if (!outcome.isFailure()) return switch (outcome.getResponse().getStatus()) {
            case WALLET_OPERATION_STATUS_SUCCEEDED -> HttpStatus.OK;
            case WALLET_OPERATION_STATUS_REFUND_NOT_ALLOWED, WALLET_OPERATION_STATUS_INSUFFICIENT_FUNDS -> HttpStatus.UNPROCESSABLE_CONTENT;
            case WALLET_OPERATION_STATUS_WALLET_UNAVAILABLE -> HttpStatus.NOT_FOUND;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        if (!(outcome.getError().getCode() instanceof WalletErrorCode code)) return HttpStatus.INTERNAL_SERVER_ERROR;
        return switch (code) {
            case INVALID_REQUEST, INVALID_WALLET_ID, CURRENCY_MISMATCH -> HttpStatus.BAD_REQUEST;
            case WALLET_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}