package com.playtomic.tests.wallet.models;

import com.playtomic.tests.common.contracts.models.IModel;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.io.Serial;

/**
 * Identifies a PayPal order for subsequent capture.
 */
@Data
@AllArgsConstructor
public class PayPalOrder implements IModel {
    @Serial
    private static final long serialVersionUID = -8896488947738429252L;

    private String id;
    private String amount;
}
