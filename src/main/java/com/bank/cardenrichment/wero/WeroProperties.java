package com.bank.cardenrichment.wero;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/** Our PEM key pair, e.g. {@code wero.private-key=file:/secrets/wero.key}, {@code wero.certificate=file:/secrets/wero.cer}. */
@ConfigurationProperties("wero")
public record WeroProperties(Resource privateKey, Resource certificate) {
}
