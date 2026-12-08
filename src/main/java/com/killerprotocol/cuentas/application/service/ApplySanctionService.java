package com.killerprotocol.cuentas.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;
import com.killerprotocol.cuentas.application.event.SancionType;
import com.killerprotocol.cuentas.application.port.in.ApplySanctionUseCase;
import com.killerprotocol.cuentas.application.port.out.AccountRepository;
import com.killerprotocol.cuentas.application.port.out.RefreshTokenRepository;
import com.killerprotocol.cuentas.domain.exception.CuentaNoEncontradaException;
import com.killerprotocol.cuentas.domain.model.Account;

public class ApplySanctionService implements ApplySanctionUseCase {

    private final AccountRepository cuentas;
    private final RefreshTokenRepository refreshTokens;
    private final Clock clock;

    public ApplySanctionService(AccountRepository cuentas, RefreshTokenRepository refreshTokens,
                                Clock clock) {
        this.cuentas = Objects.requireNonNull(cuentas, "cuentas");
        this.refreshTokens = Objects.requireNonNull(refreshTokens, "refreshTokens");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void aplicar(SancionAplicadaEvent evento) {
        Objects.requireNonNull(evento, "evento");

        Account cuenta = cuentas.buscarPorId(evento.playerId());
        if (cuenta == null) {
            throw new CuentaNoEncontradaException(evento.playerId());
        }

        switch (evento.type()) {
            case SUSPENSION -> {
                Instant until = evento.until() != null
                        ? evento.until()
                        : clock.instant(); // TODO(contrato)
                cuenta.aplicarSuspencion(until);
                cuentas.guardar(cuenta);
                refreshTokens.revocarPorAccount(cuenta.id());
            }
            case BAN -> {
                cuenta.aplicarBan();
                cuentas.guardar(cuenta);
                refreshTokens.revocarPorAccount(cuenta.id());
            }
            case WARNING -> {

            }
        }
    }
}
