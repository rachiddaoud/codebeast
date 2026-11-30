package com.bank.cardenrichment.p7m;

import java.util.List;

/**
 * @param content     the original document
 * @param layers      what was unwrapped, outermost first: "encrypted", "signed"
 * @param signers     subject of each certificate whose signature was verified
 * @param filename    the document's file name when the S/MIME message gives one, else null
 * @param contentType the document's MIME type when the S/MIME message gives one, else null
 */
public record P7mResult(byte[] content, List<String> layers, List<String> signers,
                        String filename, String contentType) {

    P7mResult(byte[] content, List<String> layers, List<String> signers) {
        this(content, layers, signers, null, null);
    }
}
