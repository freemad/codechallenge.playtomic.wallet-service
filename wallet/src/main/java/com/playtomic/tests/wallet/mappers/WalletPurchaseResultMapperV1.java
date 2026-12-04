package com.playtomic.tests.wallet.mappers;

import com.playtomic.tests.wallet.dtos.WalletPurchaseResultDtoV1;
import com.playtomic.tests.wallet.models.WalletOperationModel;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface WalletPurchaseResultMapperV1 {
    @Mapping(target = "operationId", source = "id")
    @Mapping(target = "operationType", source = "type.name")
    @Mapping(target = "status", source = "status.name")
    WalletPurchaseResultDtoV1 toDto(WalletOperationModel operation);
}
