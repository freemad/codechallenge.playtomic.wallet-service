package com.playtomic.tests.wallet.exceptions;

import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.wallet.enums.WalletErrorCode;
import lombok.Getter;

import java.io.Serial;

/** Identifies the reason a wallet mutation cannot proceed. */
@Getter
public class WalletMutationException extends BusinessException {
    @Serial
    private static final long serialVersionUID = 3783678261205046319L;

    private final Reason reason;

    /** Creates an exception reporting the reason the mutation failed. */
    public WalletMutationException(Reason reason, String message) {
        super(reason.code, reason == Reason.INVALID_REQUEST ? message : "");
        this.reason = reason;
    }

    /** Distinguishes failure conditions during wallet mutation. */
    public enum Reason {
        WALLET_NOT_FOUND(WalletErrorCode.WALLET_NOT_FOUND),
        INVALID_REQUEST(WalletErrorCode.INVALID_REQUEST),
        CURRENCY_MISMATCH(WalletErrorCode.CURRENCY_MISMATCH),
        IDEMPOTENCY_CONFLICT(WalletErrorCode.IDEMPOTENCY_CONFLICT);

        private final WalletErrorCode code;

        Reason(WalletErrorCode code) {
            this.code = code;
        }
    }
}
