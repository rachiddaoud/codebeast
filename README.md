# card-enrichment-api

## Checking a received encrypted file (.p7m / S/MIME)

The file we receive is an encrypted e-mail: headers (`Date:`, `Message-ID:`, `MIME-Version:`,
`Content-type: application/pkcs7-mime; smime-type=enveloped-data`, `Content-Transfer-Encoding: base64`),
an empty line, then the encrypted content in base64.

### 1. Save it to a file, exactly as received

Headers, empty line and base64 together. From code, to avoid copy-paste changes:

```java
Files.write(Path.of("/tmp/received.eml"), resource.getContentAsByteArray());
```

### 2. See who the file was encrypted for

```
openssl cms -cmsout -print -in /tmp/received.eml | grep -A4 -E "issuerAndSerialNumber|subjectKeyIdentifier"
```

If you only have the base64 part:

```
base64 -d base64-only.txt > /tmp/received.p7m
openssl cms -cmsout -print -inform DER -in /tmp/received.p7m | grep -A4 -E "issuerAndSerialNumber|subjectKeyIdentifier"
```

### 3. Compare with our certificate

```
openssl x509 -in our.cert -noout -subject -issuer -serial -ext subjectKeyIdentifier
grep -c BEGIN our.cert          # more than 1: only the first certificate is used, make sure it is ours
```

Check that our key belongs to our certificate (both lines must be identical):

```
openssl x509 -noout -pubkey -in our.cert
openssl pkey -pubout -in our.key
```

### 4. Try decrypting with the key alone

```
openssl cms -decrypt -in /tmp/received.eml -inkey our.key -out /tmp/report
```

- Issuer and serial match ours but the app still fails: problem on our side.
- They don't match but step 4 works: the key is right, the `.cert` file is the wrong one (renewed certificate, or a bundle with another certificate first).
- They don't match and step 4 fails: the file was not encrypted for us. Send the sender our current `.cert`.
