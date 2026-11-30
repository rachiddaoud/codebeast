package com.bank.cardenrichment.wero;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * report.eml is built like the real one: CSV -> gzip -> MIME application/gzip -> signed -> encrypted
 * for test.cert (a throwaway key pair).
 */
class WeroReportDecryptorTest {

    @Test
    void decryptsTheReportIntoTheCsv() throws Exception {
        WeroReportDecryptor decryptor = decryptor("test.cert");

        try (InputStream csv = decryptor.decrypt(resource("report.eml").getInputStream())) {
            assertThat(new String(csv.readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("id;amount\n1;42.00\n2;13.50\n");
        }
    }

    @Test
    void refusesAReportEncryptedForAnotherCertificate() throws Exception {
        WeroReportDecryptor decryptor = decryptor("other.cert");

        assertThatThrownBy(() -> decryptor.decrypt(resource("report.eml").getInputStream()))
                .isInstanceOf(WeroReportException.class)
                .hasMessageContaining("not encrypted for our certificate");
    }

    @Test
    void refusesAnAlteredReport() throws Exception {
        WeroReportDecryptor decryptor = decryptor("test.cert");
        byte[] report = resource("report.eml").getContentAsByteArray();
        report[report.length - 20] ^= 1; // flip a bit in the encrypted body

        assertThatThrownBy(() -> decryptor.decrypt(new java.io.ByteArrayInputStream(report)))
                .isInstanceOf(WeroReportException.class);
    }

    static WeroReportDecryptor decryptor(String certificate) throws Exception {
        return new WeroReportDecryptor(new WeroProperties(resource("test.key"), resource(certificate)));
    }

    static ClassPathResource resource(String name) {
        return new ClassPathResource("wero/" + name);
    }
}
