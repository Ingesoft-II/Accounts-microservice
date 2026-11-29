package com.killerprotocol.cuentas.application.port.in;

import com.killerprotocol.cuentas.application.event.SancionAplicadaEvent;

public interface ApplySanctionUseCase {

    void aplicar(SancionAplicadaEvent evento);
}
