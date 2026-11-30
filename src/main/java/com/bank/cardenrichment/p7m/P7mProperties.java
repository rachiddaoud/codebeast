package com.bank.cardenrichment.p7m;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/**
 * Our key pair for encrypted .p7m files (CMS EnvelopedData), e.g.
 * {@code p7m.private-key=file:/secrets/p7m.key}, {@code p7m.certificate=file:/secrets/p7m.cert}.
 * Both are PEM or DER. {@code key-password} is only needed when the key file is itself encrypted.
 * Signed-only .p7m files need none of this.
 */
@ConfigurationProperties("p7m")
public record P7mProperties(Resource privateKey, Resource certificate, String keyPassword) {
}
