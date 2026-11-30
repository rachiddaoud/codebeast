package com.bank.cardenrichment.p7m;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fixtures made with openssl (see src/test/resources/p7m): test.key/test.cert is the recipient. */
class P7mDecryptorTest {

    static final String DOCUMENT = "<invoice>42</invoice>\n";

    final P7mDecryptor decryptor = new P7mDecryptor(
            new P7mProperties(resource("test.key"), resource("test.cert"), null));

    @Test
    void decryptsEnvelopedData() throws IOException {
        P7mResult result = decryptor.decrypt(bytes("encrypted.xml.p7m"));

        assertThat(text(result)).isEqualTo(DOCUMENT);
        assertThat(result.layers()).containsExactly("encrypted");
    }

    @Test
    void extractsAndVerifiesSignedData() throws IOException {
        P7mResult result = new P7mDecryptor(new P7mProperties(null, null, null)).decrypt(bytes("signed.xml.p7m"));

        assertThat(text(result)).isEqualTo(DOCUMENT);
        assertThat(result.signers()).containsExactly("CN=p7m test sender");
    }

    @Test
    void unwrapsSignedThenEncryptedPem() throws IOException {
        P7mResult result = decryptor.decrypt(bytes("signed-encrypted.xml.p7m"));

        assertThat(text(result)).isEqualTo(DOCUMENT);
        assertThat(result.layers()).containsExactly("encrypted", "signed");
    }

    @Test
    void opensSmimeMessageInsideJson() throws IOException {
        P7mResult result = decryptor.decrypt(resource("smime-message.json"));

        assertThat(new String(result.content(), StandardCharsets.UTF_8)).isEqualTo("id;amount\r\n1;42.00\r\n");
        assertThat(result.filename()).isEqualTo("reconciliation-report.csv");
        assertThat(result.contentType()).startsWith("text/csv");
        assertThat(result.layers()).containsExactly("encrypted", "signed");
        assertThat(result.signers()).containsExactly("CN=p7m test sender");
    }

    @Test
    void endsWithTheCsvWhenTheSignedPartIsGzip() throws IOException {
        P7mResult result = decryptor.decrypt(resource("wero-gzip.eml"));

        assertThat(new String(result.inputStream().readAllBytes(), StandardCharsets.UTF_8))
                .isEqualTo("id;amount\n1;42.00\n2;13.50\n");
        assertThat(result.filename()).isEqualTo("wero-report.csv");
        assertThat(result.layers()).containsExactly("encrypted", "signed", "gzip");
        assertThat(result.signers()).containsExactly("CN=p7m test sender");
    }

    @Test
    void opensBareSmimeMessage() throws IOException {
        P7mResult result = decryptor.decrypt(resource("smime-message.eml"));

        assertThat(result.filename()).isEqualTo("reconciliation-report.csv");
    }

    @Test
    void opensSmimeMessageSentAsJsonString() throws IOException {
        String eml = new String(bytes("smime-message.eml"), StandardCharsets.UTF_8);
        String jsonString = "\"" + eml.replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n") + "\"";

        assertThat(decryptor.decrypt(jsonString.getBytes(StandardCharsets.UTF_8)).filename())
                .isEqualTo("reconciliation-report.csv");
    }

    @Test
    void jsonWithoutSmimeMessageIsRejected() {
        assertThatThrownBy(() -> decryptor.decrypt("{\"message\":\"hello\"}".getBytes(StandardCharsets.UTF_8)))
                .hasMessageContaining("No S/MIME message");
    }

    @Test
    void readsPasswordProtectedKey() throws IOException {
        P7mDecryptor withEncryptedKey = new P7mDecryptor(
                new P7mProperties(resource("test-encrypted.key"), resource("test.cert"), "secret"));

        assertThat(text(withEncryptedKey.decrypt(bytes("encrypted.xml.p7m")))).isEqualTo(DOCUMENT);
    }

    @Test
    void rejectsTamperedSignature() throws IOException {
        byte[] p7m = bytes("signed.xml.p7m");
        String der = new String(p7m, StandardCharsets.ISO_8859_1).replace("42", "43");

        assertThatThrownBy(() -> decryptor.decrypt(der.getBytes(StandardCharsets.ISO_8859_1)))
                .isInstanceOf(P7mException.class)
                .hasMessageContaining("Invalid signature");
    }

    @Test
    void wrongCertificateShowsBothSidesReadably() throws IOException {
        P7mDecryptor withOtherCert = new P7mDecryptor(
                new P7mProperties(resource("test.key"), resource("other.cert"), null));

        assertThatThrownBy(() -> withOtherCert.decrypt(bytes("encrypted.xml.p7m")))
                .hasMessageContaining("Ours: subject CN=p7m other")
                .hasMessageContaining("In the file: [issuer CN=p7m test recipient, serial ");
    }

    @Test
    void encryptedFileWithoutKeyExplainsWhatIsMissing() throws IOException {
        assertThatThrownBy(() -> new P7mDecryptor(new P7mProperties(null, null, null))
                .decrypt(bytes("encrypted.xml.p7m")))
                .hasMessageContaining("p7m.private-key");
    }

    static ClassPathResource resource(String name) {
        return new ClassPathResource("p7m/" + name);
    }

    static byte[] bytes(String name) throws IOException {
        return resource(name).getContentAsByteArray();
    }

    static String text(P7mResult result) {
        return new String(result.content(), StandardCharsets.UTF_8);
    }
}
