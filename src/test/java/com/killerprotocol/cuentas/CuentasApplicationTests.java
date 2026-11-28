package com.killerprotocol.cuentas;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import com.killerprotocol.cuentas.application.port.out.EventPublisher;

@SpringBootTest
@ActiveProfiles("dev")
class CuentasApplicationTests {

    @MockBean
    private EventPublisher eventPublisher;

    @Test
    void contextLoads() {
    }
}
