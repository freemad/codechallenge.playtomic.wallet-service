package com.playtomic.tests.wallet.models;

import com.playtomic.tests.common.contracts.models.IModel;
import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.wallet.entities.WalletAuditScheduleEntity;
import com.playtomic.tests.wallet.entities.WalletLedgerEntity;
import lombok.Data;

import java.io.Serial;
import java.math.BigDecimal;

@Data
public final class BalanceAuditTotal implements IModel {
    @Serial
    private static final long serialVersionUID = -2097304297146822981L;

    private final String currency;
    private BigDecimal balance;
    private long sequence;
    private boolean continuous = true;

    public BalanceAuditTotal(WalletAuditScheduleEntity schedule) {
        currency = schedule.getCurrency();
        boolean verified = schedule.getVerifiedSequence() != null;
        if (verified == (schedule.getVerifiedBalance() == null)) {
            throw new BusinessException(CommonErrorCode.ILLEGAL_STATE_EXCEPTION,
                    "Wallet audit schedule has inconsistent verified state: " + schedule);
        }
        balance = verified ? schedule.getVerifiedBalance() : schedule.getOpeningBalance();
        sequence = verified ? schedule.getVerifiedSequence() : schedule.getOpeningSequence();
    }

    public BalanceAuditTotal add(WalletLedgerEntity posting) {
        continuous &= posting.getSequence() == sequence + 1 && currency.equals(posting.getCurrency());
        balance = balance.add(posting.getDelta());
        sequence = posting.getSequence();
        return this;
    }
}
