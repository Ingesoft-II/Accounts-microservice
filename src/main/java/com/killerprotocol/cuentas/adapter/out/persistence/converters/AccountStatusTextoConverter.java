package com.killerprotocol.cuentas.adapter.out.persistence.converters;

import com.killerprotocol.cuentas.domain.model.AccountStatus;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class AccountStatusTextoConverter implements AttributeConverter<AccountStatus, String> {

    @Override
    public String convertToDatabaseColumn(AccountStatus status) {
        return status == null ? null : status.name();
    }

    @Override
    public AccountStatus convertToEntityAttribute(String texto) {
        return texto == null ? null : AccountStatus.valueOf(texto);
    }
}
