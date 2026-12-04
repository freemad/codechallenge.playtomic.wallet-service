package com.playtomic.tests.wallet.dtos;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.playtomic.tests.common.contracts.dtos.IDto;
import lombok.Value;

import java.io.Serial;
import java.math.BigDecimal;

/** Immutable result of this debit or return, not the wallet's current balance. */
@Value
@JsonIgnoreProperties({"type", "version"})
public class WalletPurchaseResultDtoV1 implements IDto {
    @Serial
    private static final long serialVersionUID = 6623154829943072832L;
    String type = "wallet-purchase-result";
    String version = "1";

    String operationId;
    String operationType;
    String purchaseOperationId;
    String walletId;
    String status;
    BigDecimal amount;
    String currency;
    BigDecimal resultingBalance;
}
