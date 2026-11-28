package com.killerprotocol.cuentas.adapter.out.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import com.killerprotocol.cuentas.application.port.out.EmailSender;

public class SmtpEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(SmtpEmailSender.class);

    private final JavaMailSender mailSender;

    public SmtpEmailSender(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Override
    public void enviar(String destinatario, String asunto, String cuerpo) {

        log.debug("enviando correo a {} (contenido omitido)", destinatario);
        try {
            SimpleMailMessage mensaje = new SimpleMailMessage();
            mensaje.setTo(destinatario);
            mensaje.setSubject(asunto);
            mensaje.setText(cuerpo);
            mailSender.send(mensaje);
            log.info("correo enviado a {}", destinatario);
        } catch (RuntimeException e) {

            log.error("no se pudo enviar el correo a {}: {}", destinatario, e.getMessage());
            throw e;
        }
    }
}
