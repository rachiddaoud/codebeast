package com.bank.cardenrichment.p7m;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;

/**
 * @param content     the original document
 * @param layers      what was unwrapped, outermost first: "encrypted", "signed", "gzip"
 * @param signers     subject of each certificate whose signature was verified
 * @param filename    the document's file name when the message or the gzip header gives one, else null
 * @param contentType the document's MIME type when the S/MIME message gives one, else null
 */
public record P7mResult(byte[] content, List<String> layers, List<String> signers,
                        String filename, String contentType) {

    P7mResult(byte[] content, List<String> layers, List<String> signers) {
        this(content, layers, signers, null, null);
    }

    /** The document as a stream, e.g. to write it to a share. */
    public InputStream inputStream() {
        return new ByteArrayInputStream(content);
    }
}
