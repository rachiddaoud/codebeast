package com.bank.cardenrichment.wero;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientId;
import org.bouncycastle.mail.smime.SMIMEEnveloped;
import org.bouncycastle.mail.smime.SMIMESigned;
import org.bouncycastle.mail.smime.SMIMEUtil;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Objects;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

/**
 * Turns the Wero reconciliation report we receive into the CSV inside. The file is an S/MIME e-mail:
 * <ol>
 *   <li>encrypted for our certificate ({@code openssl cms -decrypt -inkey wero.key -recip wero.cer})</li>
 *   <li>signed by Wero ({@code openssl cms -verify -noverify}): only unwrapped, the signature is not checked</li>
 *   <li>a MIME part {@code Content-Type: application/gzip}</li>
 *   <li>gzip of the CSV</li>
 * </ol>
 */
@Component
@EnableConfigurationProperties(WeroProperties.class)
public class WeroReportDecryptor {

    private static final Session MAIL = Session.getInstance(new Properties());

    private final PrivateKey privateKey;
    private final X509Certificate certificate;

    public WeroReportDecryptor(WeroProperties properties) throws IOException, GeneralSecurityException {
        this.privateKey = readPrivateKey(Objects.requireNonNull(properties.privateKey(), "Set wero.private-key"));
        this.certificate = readCertificate(Objects.requireNonNull(properties.certificate(), "Set wero.certificate"));
    }

    /**
     * @return the CSV, to be closed by the caller
     * @throws WeroReportException if any step fails (not encrypted for our certificate, corrupted file...)
     */
    public InputStream decrypt(InputStream report) {
        try {
            SMIMEEnveloped encrypted = new SMIMEEnveloped(new MimeMessage(MAIL, report));
            RecipientInformation forUs = encrypted.getRecipientInfos().get(new JceKeyTransRecipientId(certificate));
            byte[] decrypted = forUs.getContent(new JceKeyTransEnvelopedRecipient(privateKey));

            MimeBodyPart gzipPart = new SMIMESigned(SMIMEUtil.toMimeBodyPart(decrypted)).getContent();
            return new GZIPInputStream(gzipPart.getInputStream());
        } catch (Exception e) {
            throw new WeroReportException("Cannot decrypt the report (not encrypted for our certificate, or corrupted)", e);
        }
    }

    /** PEM, PKCS#8 ({@code BEGIN PRIVATE KEY}) or PKCS#1 ({@code BEGIN RSA PRIVATE KEY}). */
    private static PrivateKey readPrivateKey(Resource pem) throws IOException {
        try (PEMParser parser = new PEMParser(new InputStreamReader(pem.getInputStream(), StandardCharsets.US_ASCII))) {
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
            return switch (parser.readObject()) {
                case PrivateKeyInfo info -> converter.getPrivateKey(info);
                case PEMKeyPair pair -> converter.getKeyPair(pair).getPrivate();
                case null, default -> throw new IllegalStateException("No unencrypted PEM private key in " + pem);
            };
        }
    }

    /** PEM or DER. */
    private static X509Certificate readCertificate(Resource cert) throws IOException, GeneralSecurityException {
        try (InputStream in = cert.getInputStream()) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }
}
