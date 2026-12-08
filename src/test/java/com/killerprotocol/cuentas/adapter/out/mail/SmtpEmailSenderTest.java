package com.killerprotocol.cuentas.adapter.out.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

class SmtpEmailSenderTest {

    private static final String DESTINATARIO = "ana.kp@gmail.com";
    private static final String ASUNTO = "Tu código de Killer Protocol";
    private static final String CODIGO = "123456";

    private JavaMailSender mailSender;
    private SmtpEmailSender sender;
    private ListAppender<ILoggingEvent> logEvents;

    @BeforeEach
    void setUp() {
        mailSender = mock(JavaMailSender.class);
        sender = new SmtpEmailSender(mailSender);
        Logger logger = (Logger) LoggerFactory.getLogger(SmtpEmailSender.class);
        logEvents = new ListAppender<>();
        logEvents.start();
        logger.addAppender(logEvents);
    }

    @AfterEach
    void tearDown() {
        Logger logger = (Logger) LoggerFactory.getLogger(SmtpEmailSender.class);
        logger.detachAppender(logEvents);
    }

    @Test
    void enviaAlDestinatarioConElAsuntoYElCodigoEnElCuerpo() throws Exception {
        sender.enviar(DESTINATARIO, ASUNTO, "Tu código de verificación de Killer Protocol es: "
                + CODIGO + ". Válido durante 5 minutos.");

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage enviado = captor.getValue();

        assertThat(enviado.getTo()).containsExactly(DESTINATARIO);
        assertThat(enviado.getSubject()).isEqualTo(ASUNTO);
        assertThat(enviado.getText()).contains(CODIGO);
    }

    @Test
    void nuncaRegistraElCodigoEnLosLogs() {
        sender.enviar(DESTINATARIO, ASUNTO, "Tu código de verificación es: " + CODIGO);

        String todosLosLogs = eventosEnTexto();
        assertThat(todosLosLogs).contains(DESTINATARIO);
        assertThat(todosLosLogs).doesNotContain(CODIGO);
    }

    @Test
    void enFalloTampocoRegistraElCodigoYPropagaLaExcepcion() {
        doThrow(new MailPreparationException("servidor de correo no disponible",
                new IllegalStateException("smtp no disponible")))
                .when(mailSender).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> sender.enviar(DESTINATARIO, ASUNTO,
                "Tu código de verificación es: " + CODIGO))
                .isInstanceOf(MailPreparationException.class)
                .hasMessageContaining("servidor de correo no disponible");

        String todosLosLogs = eventosEnTexto();
        assertThat(todosLosLogs).contains(DESTINATARIO);
        assertThat(todosLosLogs).doesNotContain(CODIGO);
    }

    private String eventosEnTexto() {
        return logEvents.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining(" | "));
    }
}
