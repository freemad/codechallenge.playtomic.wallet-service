package com.playtomic.tests.wallet.models;

import com.playtomic.tests.common.enums.CommonErrorCode;
import com.playtomic.tests.common.exceptions.BusinessException;
import com.playtomic.tests.wallet.entities.WalletAuditScheduleEntity;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BalanceAuditTotalTest {
    @ParameterizedTest
    @CsvSource({"15.25,", ",2"})
    void rejectsIncompleteVerifiedCheckpoint(BigDecimal verifiedBalance, Long verifiedSequence) {
        var schedule = new WalletAuditScheduleEntity("wallet", "EUR", BigDecimal.TEN, 0L,
                verifiedBalance, verifiedSequence, Instant.EPOCH, null, false, Instant.EPOCH);

        var failure = assertThrows(BusinessException.class, () -> new BalanceAuditTotal(schedule));
        assertEquals(CommonErrorCode.ILLEGAL_STATE_EXCEPTION, failure.getErrorCode());
    }
}

