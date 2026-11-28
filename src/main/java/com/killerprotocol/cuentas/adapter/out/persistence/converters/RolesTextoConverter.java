package com.killerprotocol.cuentas.adapter.out.persistence.converters;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import com.killerprotocol.cuentas.domain.model.Role;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class RolesTextoConverter implements AttributeConverter<Set<Role>, String> {

    @Override
    public String convertToDatabaseColumn(Set<Role> roles) {
        if (roles == null) {
            return null;
        }
        StringBuilder texto = new StringBuilder();
        for (Role rol : Role.values()) {
            if (roles.contains(rol)) {
                if (texto.length() > 0) {
                    texto.append(',');
                }
                texto.append(rol.name());
            }
        }
        return texto.toString();
    }

    @Override
    public Set<Role> convertToEntityAttribute(String texto) {
        if (texto == null || texto.isBlank()) {
            return Set.of();
        }
        Set<Role> roles = new LinkedHashSet<>();
        for (String parte : Arrays.asList(texto.split(","))) {
            String token = parte.trim();
            if (!token.isEmpty()) {
                roles.add(Role.valueOf(token));
            }
        }
        return roles;
    }
}
