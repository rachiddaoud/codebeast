package com.bank.cardenrichment.wero;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientId;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.mail.smime.SMIMEEnveloped;
import org.bouncycastle.mail.smime.SMIMEException;
import org.bouncycastle.mail.smime.SMIMESigned;
import org.bouncycastle.mail.smime.SMIMEUtil;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.util.Store;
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
import java.util.Collection;
import java.util.Objects;
import java.util.Properties;
import java.util.zip.GZIPInputStream;

/**
 * Turns the Wero reconciliation report we receive into the CSV inside. The file is an S/MIME e-mail:
 * <ol>
 *   <li>encrypted for our certificate ({@code openssl cms -decrypt -inkey wero.key -recip wero.cer})</li>
 *   <li>signed by Wero ({@code openssl cms -verify -noverify}: signature checked, signer not trusted-chain checked)</li>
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

    /** @return the CSV, to be closed by the caller */
    public InputStream decrypt(InputStream report) throws IOException {
        try {
            SMIMEEnveloped encrypted = new SMIMEEnveloped(new MimeMessage(MAIL, report));
            RecipientInformation forUs = encrypted.getRecipientInfos().get(new JceKeyTransRecipientId(certificate));
            if (forUs == null) {
                throw new WeroReportException("Report not encrypted for our certificate (serial "
                        + certificate.getSerialNumber().toString(16).toUpperCase() + ")");
            }
            byte[] decrypted = forUs.getContent(new JceKeyTransEnvelopedRecipient(privateKey));

            SMIMESigned signed = new SMIMESigned(SMIMEUtil.toMimeBodyPart(decrypted));
            verifySignatures(signed);

            return new GZIPInputStream(signed.getContent().getInputStream());
        } catch (MessagingException | CMSException | SMIMEException | GeneralSecurityException e) {
            throw new WeroReportException("Cannot decrypt the report: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked") // BouncyCastle's SignerId is a raw Selector
    private static void verifySignatures(SMIMESigned signed) throws CMSException, GeneralSecurityException {
        Store<X509CertificateHolder> certificates = signed.getCertificates();
        for (SignerInformation signer : signed.getSignerInfos().getSigners()) {
            Collection<X509CertificateHolder> matches = certificates.getMatches(signer.getSID());
            X509CertificateHolder cert = matches.stream().findFirst()
                    .orElseThrow(() -> new WeroReportException("Signer certificate missing from the report"));
            try {
                if (!signer.verify(new JcaSimpleSignerInfoVerifierBuilder().build(cert))) {
                    throw new WeroReportException("Invalid signature by " + cert.getSubject());
                }
            } catch (org.bouncycastle.operator.OperatorCreationException e) {
                throw new GeneralSecurityException(e);
            } catch (org.bouncycastle.cms.CMSSignerDigestMismatchException e) {
                throw new WeroReportException("Invalid signature by " + cert.getSubject() + ": report altered", e);
            }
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
