package com.playtomic.tests.wallet.dtos;

import com.playtomic.tests.common.contracts.dtos.IDto;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;

import java.io.Serial;
import java.math.BigDecimal;

/** Money moved by a local purchase or return; never carries card information. */
@Getter
@Setter
@JsonIgnoreProperties({"type", "version"})
public class WalletPurchaseAmountDtoV1 implements IDto {
    @Serial
    private static final long serialVersionUID = 2247355910781296182L;
    private final String type = "wallet-purchase-amount";
    private final String version = "1";

    private BigDecimal amount;
    private String currency;
}
