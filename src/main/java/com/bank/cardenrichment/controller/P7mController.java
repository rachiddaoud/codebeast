package com.bank.cardenrichment.controller;

import com.bank.cardenrichment.p7m.P7mDecryptor;
import com.bank.cardenrichment.p7m.P7mResult;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Send a .p7m, an S/MIME e-mail or the JSON wrapping one; get the original document back,
 * named after the attachment when the e-mail gives a name.
 */
@RestController
@RequiredArgsConstructor
public class P7mController {

    private final P7mDecryptor decryptor;

    @PostMapping(path = "/p7m/decrypt", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_card-enrichment:read')")
    public ResponseEntity<byte[]> decryptFile(@RequestParam("file") MultipartFile file) throws IOException {
        String name = file.getOriginalFilename() == null ? "document"
                : file.getOriginalFilename().replaceFirst("(?i)\\.(p7m|json|eml)$", "");
        return document(decryptor.decrypt(file.getBytes()), name);
    }

    @PostMapping(path = "/p7m/decrypt", consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_card-enrichment:read')")
    public ResponseEntity<byte[]> decryptJson(@RequestBody byte[] json) {
        return document(decryptor.decrypt(json), "document");
    }

    private static ResponseEntity<byte[]> document(P7mResult result, String fallbackName) {
        String name = result.filename() != null ? result.filename() : fallbackName;
        MediaType type = result.contentType() != null
                ? MediaType.parseMediaType(result.contentType().replaceAll("\\s+", " "))
                : MediaType.APPLICATION_OCTET_STREAM;
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .header("X-P7m-Layers", String.join(",", result.layers()))
                .body(result.content());
    }
}
