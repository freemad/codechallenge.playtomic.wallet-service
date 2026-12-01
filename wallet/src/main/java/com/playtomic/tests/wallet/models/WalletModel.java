package com.playtomic.tests.wallet.models;

import com.playtomic.tests.common.contracts.models.IModel;
import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import lombok.NonNull;
import lombok.Value;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.math.BigDecimal;

/** Represents a wallet and its balance outside the persistence layer. */
@Value
@Accessors(chain = true)
public class WalletModel implements IModel {
    @Serial
    private static final long serialVersionUID = -1355628255156333806L;

    String id;

    BigDecimal balance;

    String currency;

    /** Creates a wallet model with the given identity, balance and currency. */
    public WalletModel(String id, @NonNull BigDecimal balance, String currency) {
        if (id == null || id.isBlank()) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION, "Wallet ID is required");
        }
        if (currency == null || currency.isBlank()) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_ARGUMENT_EXCEPTION, "Wallet currency is required");
        }
        this.id = id;
        this.balance = balance;
        this.currency = currency;
    }
}