package com.bank.cardenrichment.p7m;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.bouncycastle.mail.smime.SMIMESigned;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cms.CMSAuthEnvelopedData;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.KeyAgreeRecipientInformation;
import org.bouncycastle.cms.KeyTransRecipientInformation;
import org.bouncycastle.cms.Recipient;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.RecipientInformationStore;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JceKeyAgreeEnvelopedRecipient;
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMEncryptedKeyPair;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8DecryptorProviderBuilder;
import org.bouncycastle.openssl.jcajce.JcePEMDecryptorProviderBuilder;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;
import org.bouncycastle.util.Store;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Opens a .p7m (CMS / PKCS#7) file and returns the original document.
 * <ul>
 *   <li>EnvelopedData / AuthEnvelopedData (encrypted to us): decrypted with our private key.</li>
 *   <li>SignedData (signed, not encrypted, e.g. Italian {@code .xml.p7m} invoices): every signature is
 *       checked against the certificate embedded in the file, then the content is extracted.</li>
 *   <li>Layers are unwrapped until plain data comes out (signed then encrypted is common).</li>
 * </ul>
 * Accepts DER, base64 and PEM ({@code -----BEGIN PKCS7-----}) input, a whole S/MIME e-mail
 * ({@code Content-Type: application/pkcs7-mime; smime-type=enveloped-data}, base64 body), or a JSON
 * document holding such an e-mail in one of its string fields.
 * For S/MIME, the decrypted MIME entity is unwrapped further (multipart/signed, attachments) and the
 * document's file name and type are returned.
 * The signer's certificate is not checked against a trust store: a valid signature proves the content
 * was not altered since it was signed by that certificate, not who owns the certificate.
 */
@Component
@EnableConfigurationProperties(P7mProperties.class)
public class P7mDecryptor {

    private static final int MAX_LAYERS = 5;
    private static final Set<ASN1ObjectIdentifier> CMS_TYPES = Set.of(CMSObjectIdentifiers.data,
            CMSObjectIdentifiers.signedData, CMSObjectIdentifiers.envelopedData, CMSObjectIdentifiers.authEnvelopedData);

    private final Provider bc = new BouncyCastleProvider();
    private final PrivateKey privateKey;
    private final X509CertificateHolder certificate;

    public P7mDecryptor(P7mProperties properties) {
        this.privateKey = properties.privateKey() == null ? null
                : readPrivateKey(properties.privateKey(), properties.keyPassword());
        this.certificate = properties.certificate() == null ? null : readCertificate(properties.certificate());
    }

    public P7mResult decrypt(Resource resource) throws IOException {
        return decrypt(resource.getContentAsByteArray());
    }

    /**
     * Decrypts the resource and writes the document into {@code directory} (created if needed),
     * named after the attachment when the e-mail gives a name, else {@code <resource name>.decrypted}.
     * An existing file with that name is replaced.
     *
     * @return the written file
     */
    public Path decryptToDirectory(Resource resource, Path directory) throws IOException {
        P7mResult result = decrypt(resource);
        String name = result.filename() != null ? result.filename()
                : (resource.getFilename() != null ? resource.getFilename() : "document") + ".decrypted";
        Files.createDirectories(directory);
        // only the file name: a name like "../x" from the sender must not escape the directory
        Path target = directory.resolve(Path.of(name).getFileName().toString());
        Files.write(target, result.content());
        return target;
    }

    /** Raw .p7m, S/MIME e-mail, or JSON wrapping an S/MIME e-mail: detected from the content. */
    public P7mResult decrypt(byte[] input) {
        byte[] data = isJson(input) ? mimeFromJson(input) : input;
        return isMime(data) ? readMime(data) : decryptCms(toDer(data));
    }

    private P7mResult decryptCms(byte[] der) {
        byte[] content = der;
        List<String> layers = new ArrayList<>();
        List<String> signers = new ArrayList<>();
        ASN1ObjectIdentifier type;
        while ((type = cmsType(content)) != null) {
            if (layers.size() == MAX_LAYERS) {
                throw new P7mException("More than " + MAX_LAYERS + " CMS layers, giving up");
            }
            try {
                if (type.equals(CMSObjectIdentifiers.envelopedData)) {
                    layers.add("encrypted");
                    content = decrypt(new CMSEnvelopedData(content).getRecipientInfos());
                } else if (type.equals(CMSObjectIdentifiers.authEnvelopedData)) {
                    layers.add("encrypted");
                    content = decrypt(new CMSAuthEnvelopedData(content).getRecipientInfos());
                } else if (type.equals(CMSObjectIdentifiers.signedData)) {
                    layers.add("signed");
                    CMSSignedData signed = new CMSSignedData(content);
                    signers.addAll(verify(signed));
                    if (signed.getSignedContent() == null) {
                        throw new P7mException("Detached signature: the .p7m holds no content, only the signature");
                    }
                    content = (byte[]) signed.getSignedContent().getContent();
                } else if (type.equals(CMSObjectIdentifiers.data)) {
                    content = ((org.bouncycastle.asn1.ASN1OctetString) ContentInfo.getInstance(content).getContent())
                            .getOctets();
                } else {
                    throw new P7mException("Unsupported CMS content type " + type);
                }
            } catch (CMSException e) {
                throw new P7mException("Invalid .p7m: " + e.getMessage(), e);
            }
        }
        if (layers.isEmpty()) {
            throw new P7mException("Not a .p7m file (no CMS structure found)");
        }
        return new P7mResult(content, layers, signers);
    }

    private static final Session MAIL = Session.getInstance(new Properties());
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern MIME_HEADER = Pattern.compile("^[!-9;-~]+:");

    /** Walks the S/MIME layers: encrypted or opaque-signed parts, multipart/signed, then the attachment. */
    private P7mResult readMime(byte[] data) {
        List<String> layers = new ArrayList<>();
        List<String> signers = new ArrayList<>();
        try {
            Part part = new MimeMessage(MAIL, new ByteArrayInputStream(data));
            for (int depth = 0; ; depth++) {
                if (depth > MAX_LAYERS) {
                    throw new P7mException("More than " + MAX_LAYERS + " MIME layers, giving up");
                }
                if (part.isMimeType("multipart/signed")) {
                    layers.add("signed");
                    SMIMESigned signed = new SMIMESigned((MimeMultipart) part.getContent());
                    signers.addAll(verify(signed));
                    part = signed.getContent();
                } else if (part.isMimeType("application/pkcs7-mime") || part.isMimeType("application/x-pkcs7-mime")) {
                    P7mResult inner = decryptCms(toDer(part.getInputStream().readAllBytes()));
                    layers.addAll(inner.layers());
                    signers.addAll(inner.signers());
                    part = new MimeBodyPart(new ByteArrayInputStream(inner.content()));
                } else if (part.isMimeType("multipart/*")) {
                    part = attachment((Multipart) part.getContent());
                } else {
                    if (layers.isEmpty()) {
                        throw new P7mException("The e-mail is neither encrypted nor signed (" + part.getContentType() + ")");
                    }
                    return new P7mResult(part.getInputStream().readAllBytes(), layers, signers,
                            part.getFileName(), part.getContentType());
                }
            }
        } catch (MessagingException | IOException | CMSException e) {
            throw new P7mException("Invalid S/MIME message: " + e.getMessage(), e);
        }
    }

    /** The first part with a file name (the attached report), else the first part. */
    private static Part attachment(Multipart multipart) throws MessagingException {
        for (int i = 0; i < multipart.getCount(); i++) {
            if (multipart.getBodyPart(i).getFileName() != null) {
                return multipart.getBodyPart(i);
            }
        }
        if (multipart.getCount() == 0) {
            throw new P7mException("Empty multipart in the S/MIME message");
        }
        return multipart.getBodyPart(0);
    }

    private static boolean isJson(byte[] data) {
        String start = new String(data, 0, Math.min(data.length, 64), StandardCharsets.UTF_8).strip();
        return start.startsWith("{") || start.startsWith("[") || start.startsWith("\"");
    }

    /** The string field of the JSON that holds the S/MIME e-mail, wherever it is. */
    private static byte[] mimeFromJson(byte[] json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new P7mException("Invalid JSON: " + e.getOriginalMessage(), e);
        }
        String mime = findMime(root);
        if (mime == null) {
            throw new P7mException("No S/MIME message (Content-Type: application/pkcs7-mime) found in the JSON");
        }
        return mime.getBytes(StandardCharsets.UTF_8);
    }

    private static String findMime(JsonNode node) {
        if (node.isString()) {
            String text = node.asString();
            String lower = text.toLowerCase(Locale.ROOT);
            return lower.contains("pkcs7-mime") || lower.contains("multipart/signed") ? text : null;
        }
        for (JsonNode child : node) {
            String found = findMime(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Starts with a header line ("Name: value"). DER, base64 and PEM never do. */
    private static boolean isMime(byte[] data) {
        String start = new String(data, 0, Math.min(data.length, 200), StandardCharsets.ISO_8859_1).stripLeading();
        return MIME_HEADER.matcher(start).find();
    }

    private byte[] decrypt(RecipientInformationStore recipients) throws CMSException {
        if (privateKey == null) {
            throw new P7mException("The file is encrypted: set p7m.private-key (and p7m.certificate)");
        }
        RecipientInformation recipient = findRecipient(recipients.getRecipients());
        Recipient decryptor = switch (recipient) {
            case KeyTransRecipientInformation r -> new JceKeyTransEnvelopedRecipient(privateKey).setProvider(bc);
            case KeyAgreeRecipientInformation r -> new JceKeyAgreeEnvelopedRecipient(privateKey).setProvider(bc);
            default -> throw new P7mException("Unsupported recipient type " + recipient.getClass().getSimpleName());
        };
        return recipient.getContent(decryptor);
    }

    /** The recipient entry made for our certificate (issuer + serial or key id), or the only one there is. */
    private RecipientInformation findRecipient(Collection<RecipientInformation> recipients) {
        if (certificate != null) {
            for (RecipientInformation r : recipients) {
                if (r.getRID().match(certificate)) {
                    return r;
                }
            }
            throw new P7mException("The file was not encrypted for our certificate (" + certificate.getSubject()
                    + ", serial " + certificate.getSerialNumber() + "). Recipients: "
                    + recipients.stream().map(r -> r.getRID().toString()).toList());
        }
        if (recipients.size() == 1) {
            return recipients.iterator().next();
        }
        throw new P7mException(recipients.size() + " recipients in the file: set p7m.certificate to pick ours");
    }

    @SuppressWarnings("unchecked")
    private List<String> verify(CMSSignedData signed) throws CMSException {
        Store<X509CertificateHolder> certs = signed.getCertificates();
        List<String> signers = new ArrayList<>();
        for (SignerInformation signer : signed.getSignerInfos().getSigners()) {
            Collection<X509CertificateHolder> matches = certs.getMatches(signer.getSID());
            if (matches.isEmpty()) {
                throw new P7mException("Signer certificate missing from the file: " + signer.getSID());
            }
            X509CertificateHolder cert = matches.iterator().next();
            try {
                if (!signer.verify(new JcaSimpleSignerInfoVerifierBuilder().setProvider(bc).build(cert))) {
                    throw new P7mException("Invalid signature by " + cert.getSubject());
                }
            } catch (org.bouncycastle.cms.CMSSignerDigestMismatchException e) {
                throw new P7mException("Invalid signature by " + cert.getSubject() + ": content was altered", e);
            } catch (CertificateException | org.bouncycastle.operator.OperatorCreationException e) {
                throw new P7mException("Cannot check signature by " + cert.getSubject(), e);
            }
            signers.add(cert.getSubject().toString());
        }
        return signers;
    }

    /** CMS content type if these bytes are a CMS ContentInfo, otherwise null (plain data). */
    private static ASN1ObjectIdentifier cmsType(byte[] bytes) {
        if (bytes.length == 0 || bytes[0] != 0x30) {
            return null;
        }
        try {
            ASN1ObjectIdentifier type = ContentInfo.getInstance(bytes).getContentType();
            return CMS_TYPES.contains(type) ? type : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** DER as is; base64 and PEM decoded. */
    private static byte[] toDer(byte[] input) {
        if (input.length > 0 && input[0] == 0x30) {
            return input;
        }
        String text = new String(input, StandardCharsets.US_ASCII)
                .replaceAll("-----(BEGIN|END) [A-Z0-9 ]+-----", "");
        try {
            return Base64.getMimeDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw new P7mException("Not a .p7m file (neither DER nor base64)", e);
        }
    }

    private PrivateKey readPrivateKey(Resource resource, String password) {
        try (InputStream in = resource.getInputStream()) {
            byte[] bytes = in.readAllBytes();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter().setProvider(bc);
            if (bytes.length > 0 && bytes[0] == 0x30) {
                return converter.getPrivateKey(PrivateKeyInfo.getInstance(bytes));
            }
            try (Reader reader = new InputStreamReader(new java.io.ByteArrayInputStream(bytes), StandardCharsets.US_ASCII);
                 PEMParser pem = new PEMParser(reader)) {
                Object o;
                while ((o = pem.readObject()) != null) {
                    switch (o) {
                        case PrivateKeyInfo info -> {
                            return converter.getPrivateKey(info);
                        }
                        case PEMKeyPair pair -> {
                            return converter.getKeyPair(pair).getPrivate();
                        }
                        case PKCS8EncryptedPrivateKeyInfo enc -> {
                            return converter.getPrivateKey(enc.decryptPrivateKeyInfo(
                                    new JceOpenSSLPKCS8DecryptorProviderBuilder().setProvider(bc)
                                            .build(requirePassword(password))));
                        }
                        case PEMEncryptedKeyPair enc -> {
                            return converter.getKeyPair(enc.decryptKeyPair(
                                    new JcePEMDecryptorProviderBuilder().setProvider(bc)
                                            .build(requirePassword(password)))).getPrivate();
                        }
                        default -> {
                            // certificate or parameters in the same file: skip
                        }
                    }
                }
            }
            throw new IllegalStateException("No private key found in " + resource.getDescription());
        } catch (IOException | org.bouncycastle.operator.OperatorCreationException
                 | org.bouncycastle.pkcs.PKCSException e) {
            throw new IllegalStateException("Cannot read private key " + resource.getDescription()
                    + " (wrong p7m.key-password?)", e);
        }
    }

    private static char[] requirePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalStateException("The private key is encrypted: set p7m.key-password");
        }
        return password.toCharArray();
    }

    private static X509CertificateHolder readCertificate(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            return new JcaX509CertificateHolder(cert);
        } catch (IOException | CertificateException e) {
            throw new IllegalStateException("Cannot read certificate " + resource.getDescription(), e);
        }
    }
}
