package io.github.pdfx.core.sign;

import io.github.pdfx.core.document.PdfSession;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.SignatureOptions;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.bouncycastle.util.Store;

/**
 * Digital signatures (CMS / adbe.pkcs7.detached, accepted by Acrobat) and validation.
 */
public final class SignatureService {

    /** A signing identity loaded from a PKCS#12 keystore. */
    public record SigningIdentity(PrivateKey key, Certificate[] chain) {
        public X509Certificate certificate() {
            return (X509Certificate) chain[0];
        }

        public String subject() {
            return certificate().getSubjectX500Principal().getName();
        }
    }

    /**
     * @param fieldName an empty signature field of the document to sign into (it shows the signature), or null
     * @param pageIndex with {@code rect}: a new visible signature there (PDF space); rect null and no field:
     *                  an invisible signature
     * @param image     a picture of the handwritten signature to show with the name (PNG), or null
     */
    public record SignatureRequest(String name, String reason, String location, String contactInfo, String fieldName,
                                   int pageIndex, io.github.pdfx.core.geom.Box rect, byte[] image) {
        public SignatureRequest(String name, String reason, String location, String contactInfo) {
            this(name, reason, location, contactInfo, null, 0, null, null);
        }
    }

    /** Names of the document's signature fields nobody has signed yet. Worker-only. */
    public static List<String> emptySignatureFields(PdfSession s) {
        List<String> out = new ArrayList<>();
        var form = s.document().getDocumentCatalog().getAcroForm(null);
        if (form != null) {
            for (var f : form.getFieldTree()) {
                if (f instanceof org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField sf
                        && sf.getSignature() == null && !sf.getWidgets().isEmpty()
                        && sf.getWidgets().get(0).getRectangle() != null
                        && sf.getWidgets().get(0).getRectangle().getWidth() > 1) {
                    out.add(sf.getFullyQualifiedName());
                }
            }
        }
        return out;
    }

    public enum Status { VALID, INVALID, MODIFIED_AFTER_SIGNING, ERROR }

    /**
     * @param coversWholeDocument false if bytes were appended after this signature (later revision)
     * @param trusted             true if the chain validates against the JDK trust store
     */
    public record SignatureInfo(String signerName, String subject, Calendar signDate, String reason, String location,
                                Status status, boolean coversWholeDocument, boolean trusted, String message) {

        /** How to show it, as Acrobat does: green, yellow (identity unknown or later changes) or red. */
        public enum Level { GOOD, UNKNOWN, BAD }

        public Level level() {
            if (status == Status.INVALID || status == Status.ERROR) {
                return Level.BAD;
            }
            return status == Status.VALID && trusted ? Level.GOOD : Level.UNKNOWN;
        }
    }

    private SignatureService() {
    }

    public static SigningIdentity loadPkcs12(Path file, char[] password) throws IOException, GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            ks.load(in, password);
        }
        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (ks.isKeyEntry(alias)) {
                PrivateKey key = (PrivateKey) ks.getKey(alias, password);
                Certificate[] chain = ks.getCertificateChain(alias);
                if (key != null && chain != null && chain.length > 0) {
                    return new SigningIdentity(key, chain);
                }
            }
        }
        throw new GeneralSecurityException("No private key found in " + file.getFileName());
    }

    /**
     * Signs the document (visible in a field or box when the request says so) and saves it incrementally to
     * {@code target}; the session
     * is re-opened from the signed file. The document must not have unsaved changes. Worker-only.
     */
    public static void sign(PdfSession s, SigningIdentity id, SignatureRequest req, Path target) throws IOException {
        if (s.undoManager().isDirty()) {
            throw new IllegalStateException("Save the document before signing it");
        }
        s.ensureFreshSource(); // incremental save appends to the bytes the document was parsed from
        PDDocument doc = s.document();
        PDSignature sig = new PDSignature();
        sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
        sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
        sig.setName(req.name() != null && !req.name().isBlank() ? req.name() : commonName(id.certificate()));
        sig.setReason(req.reason());
        sig.setLocation(req.location());
        sig.setContactInfo(req.contactInfo());
        sig.setSignDate(Calendar.getInstance());
        SignatureInterface signer = content -> cmsSign(id, content);
        // a visible signature: into an empty signature field, or a new one where the user chose
        org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget widget = null;
        org.apache.pdfbox.pdmodel.common.PDRectangle rect = null;
        var form = doc.getDocumentCatalog().getAcroForm(null);
        if (req.fieldName() != null && form != null
                && form.getField(req.fieldName()) instanceof org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField sf
                && sf.getSignature() == null) {
            sf.getCOSObject().setItem(org.apache.pdfbox.cos.COSName.V, sig.getCOSObject());
            widget = sf.getWidgets().get(0);
        } else if (req.rect() != null) {
            if (form == null) {
                form = new org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm(doc);
                doc.getDocumentCatalog().setAcroForm(form);
            }
            var sf = new org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField(form);
            sf.getCOSObject().setItem(org.apache.pdfbox.cos.COSName.V, sig.getCOSObject());
            widget = sf.getWidgets().get(0);
            var page = doc.getPage(Math.max(0, Math.min(req.pageIndex(), doc.getNumberOfPages() - 1)));
            var r = req.rect();
            widget.setRectangle(new org.apache.pdfbox.pdmodel.common.PDRectangle((float) r.x1(), (float) r.y1(),
                    (float) r.width(), (float) r.height()));
            widget.setPage(page);
            List<org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation> annots =
                    new ArrayList<>(page.getAnnotations());
            annots.add(widget);
            page.setAnnotations(annots);
            List<org.apache.pdfbox.pdmodel.interactive.form.PDField> fields = new ArrayList<>(form.getFields());
            fields.add(sf);
            form.setFields(fields);
        }
        if (widget != null) {
            rect = widget.getRectangle();
        }
        try (SignatureOptions options = new SignatureOptions()) {
            options.setPreferredSignatureSize(SignatureOptions.DEFAULT_SIGNATURE_SIZE * 2);
            doc.addSignature(sig, signer, options);
            if (widget != null && rect != null) {
                // PDFBox makes every signature without a template invisible: give it its place and its look
                widget.setRectangle(rect);
                widget.setAppearance(SignatureAppearance.build(doc, rect, sig, req));
                widget.getCOSObject().setNeedToBeUpdated(true);
            }
            try {
                s.save(target, true);
            } catch (IOException | RuntimeException e) {
                // drop the half-added signature so the user can fix the problem and sign again
                try {
                    s.reload();
                } catch (IOException restore) {
                    e.addSuppressed(restore);
                }
                throw e;
            }
        }
    }

    private static byte[] cmsSign(SigningIdentity id, InputStream content) throws IOException {
        try {
            String alg = id.key().getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA";
            CMSSignedDataGenerator gen = new CMSSignedDataGenerator();
            X509Certificate cert = id.certificate();
            ContentSigner cs = new JcaContentSignerBuilder(alg).build(id.key());
            gen.addSignerInfoGenerator(new JcaSignerInfoGeneratorBuilder(
                    new JcaDigestCalculatorProviderBuilder().build()).build(cs, cert));
            gen.addCertificates(new JcaCertStore(Arrays.asList(id.chain())));
            CMSProcessableByteArray data = new CMSProcessableByteArray(content.readAllBytes());
            return gen.generate(data, false).getEncoded();
        } catch (GeneralSecurityException | org.bouncycastle.operator.OperatorCreationException
                 | org.bouncycastle.cms.CMSException e) {
            throw new IOException("Signing failed: " + e.getMessage(), e);
        }
    }

    /** Validates all signatures of the file currently open in the session. Worker-only. */
    public static List<SignatureInfo> verify(PdfSession s) throws IOException {
        byte[] bytes = s.sourceBytes();
        if (bytes == null) {
            bytes = Files.readAllBytes(s.file());
        }
        List<SignatureInfo> out = new ArrayList<>();
        // /Contents and /ByteRange are never changed by editing, so the in-memory dictionaries can be used
        // together with the bytes of the file as loaded from disk.
        List<int[]> ranges = new ArrayList<>();
        for (PDSignature sig : s.document().getSignatureDictionaries()) {
            out.add(verifyOne(sig, bytes));
            ranges.add(sig.getByteRange());
        }
        // a signature followed by another person's signature is not "changed after signing": the later
        // revision is that signature (Acrobat: "signed and all signatures are valid")
        for (int i = 0; i < out.size(); i++) {
            SignatureInfo a = out.get(i);
            if (a.status() != Status.MODIFIED_AFTER_SIGNING || ranges.get(i) == null) {
                continue;
            }
            long end = (long) ranges.get(i)[2] + ranges.get(i)[3];
            for (int j = 0; j < out.size(); j++) {
                SignatureInfo b = out.get(j);
                int[] rb = ranges.get(j);
                if (j != i && rb != null && b.status() == Status.VALID && (long) rb[2] + rb[3] > end) {
                    out.set(i, new SignatureInfo(a.signerName(), a.subject(), a.signDate(), a.reason(), a.location(),
                            Status.VALID, false, a.trusted(), "Signature is valid. The document was signed again "
                            + "afterwards" + (b.signerName() == null ? "." : " by " + b.signerName() + ".")
                            + (a.trusted() ? "" : " Signer identity is not trusted (certificate not issued by a "
                            + "trusted authority).")));
                    break;
                }
            }
        }
        return out;
    }

    static SignatureInfo verifyOne(PDSignature sig, byte[] file) {
        String name = sig.getName();
        Calendar date = sig.getSignDate();
        try {
            int[] br = sig.getByteRange();
            if (br == null || br.length != 4) {
                return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.ERROR, false,
                        false, "Missing /ByteRange");
            }
            if (br[0] != 0 || br[1] < 0 || br[2] < br[1] || br[3] < 0 || (long) br[2] + br[3] > file.length) {
                return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.INVALID, false,
                        false, "Signature is INVALID: the file was rewritten after signing, so the signed bytes "
                                + "are no longer present.");
            }
            boolean covers = (long) br[2] + br[3] == file.length;
            byte[] contents = sig.getContents();
            byte[] signed = sig.getSignedContent(file);
            String sub = sig.getSubFilter();
            if (!"adbe.pkcs7.detached".equals(sub) && !"ETSI.CAdES.detached".equals(sub)) {
                return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.ERROR, covers,
                        false, "Unsupported signature format: " + sub);
            }
            // /Contents is zero-padded; newer Bouncy Castle versions reject trailing data, so read one DER object
            org.bouncycastle.asn1.cms.ContentInfo ci;
            try (org.bouncycastle.asn1.ASN1InputStream in = new org.bouncycastle.asn1.ASN1InputStream(contents)) {
                ci = org.bouncycastle.asn1.cms.ContentInfo.getInstance(in.readObject());
            }
            CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(signed), ci);
            Store<X509CertificateHolder> certs = cms.getCertificates();
            Collection<SignerInformation> signers = cms.getSignerInfos().getSigners();
            if (signers.isEmpty()) {
                return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.INVALID, covers,
                        false, "No signer in signature");
            }
            SignerInformation signer = signers.iterator().next();
            @SuppressWarnings("unchecked")
            Collection<X509CertificateHolder> matches = certs.getMatches(signer.getSID());
            if (matches.isEmpty()) {
                return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.INVALID, covers,
                        false, "Signer certificate not embedded");
            }
            X509CertificateHolder holder = matches.iterator().next();
            X509Certificate cert = new JcaX509CertificateConverter().getCertificate(holder);
            boolean ok;
            try {
                ok = signer.verify(new JcaSimpleSignerInfoVerifierBuilder().build(cert));
            } catch (org.bouncycastle.cms.CMSSignerDigestMismatchException mismatch) {
                ok = false; // the signed bytes were changed
            }
            boolean trusted = isTrusted(cert, certs);
            String subject = cert.getSubjectX500Principal().getName();
            if (name == null) {
                name = commonName(cert);
            }
            Status status = !ok ? Status.INVALID : covers ? Status.VALID : Status.MODIFIED_AFTER_SIGNING;
            String msg = switch (status) {
                case VALID -> "Signature is valid; document has not been modified since it was signed.";
                case MODIFIED_AFTER_SIGNING -> "Signed revision is intact, but the document was changed after signing.";
                case INVALID -> "Signature is INVALID: the signed content was altered.";
                default -> "";
            };
            if (ok && !trusted) {
                msg += " Signer identity is not trusted (certificate not issued by a trusted authority).";
            }
            return new SignatureInfo(name, subject, date, sig.getReason(), sig.getLocation(), status, covers, trusted, msg);
        } catch (Exception e) {
            return new SignatureInfo(name, null, date, sig.getReason(), sig.getLocation(), Status.ERROR, false, false,
                    "Cannot validate: " + e.getMessage());
        }
    }

    private static boolean isTrusted(X509Certificate cert, Store<X509CertificateHolder> embedded) {
        try {
            KeyStore trust = defaultTrustStore();
            if (trust == null) {
                return false;
            }
            Set<TrustAnchor> anchors = new HashSet<>();
            Enumeration<String> aliases = trust.aliases();
            while (aliases.hasMoreElements()) {
                Certificate c = trust.getCertificate(aliases.nextElement());
                if (c instanceof X509Certificate x) {
                    anchors.add(new TrustAnchor(x, null));
                }
            }
            if (anchors.isEmpty()) {
                return false;
            }
            List<X509Certificate> chain = new ArrayList<>();
            chain.add(cert);
            JcaX509CertificateConverter conv = new JcaX509CertificateConverter();
            @SuppressWarnings("unchecked")
            Collection<X509CertificateHolder> all = embedded.getMatches(null);
            for (X509CertificateHolder h : all) {
                X509Certificate x = conv.getCertificate(h);
                if (!x.equals(cert) && !x.getSubjectX500Principal().equals(x.getIssuerX500Principal())) {
                    chain.add(x);
                }
            }
            CertPath path = CertificateFactory.getInstance("X.509").generateCertPath(chain);
            PKIXParameters params = new PKIXParameters(anchors);
            params.setRevocationEnabled(false); // online revocation checking is opt-in (not implemented yet)
            CertPathValidator.getInstance("PKIX").validate(path, params);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static KeyStore defaultTrustStore() throws IOException, GeneralSecurityException {
        Path cacerts = Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");
        if (!Files.exists(cacerts)) {
            return null;
        }
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        try (InputStream in = new ByteArrayInputStream(Files.readAllBytes(cacerts))) {
            ks.load(in, null);
        }
        return ks;
    }

    /**
     * Creates a self-signed RSA identity and writes it as PKCS#12 to {@code target} (like Acrobat's
     * "Create a new Digital ID"). Others will see the signature as valid but not trusted.
     */
    public static SigningIdentity createSelfSigned(String commonName, String email, Path target, char[] password)
            throws IOException, GeneralSecurityException {
        java.security.KeyPairGenerator kpg = java.security.KeyPairGenerator.getInstance("RSA");
        kpg.initialize(3072);
        java.security.KeyPair kp = kpg.generateKeyPair();
        org.bouncycastle.asn1.x500.X500NameBuilder nb =
                new org.bouncycastle.asn1.x500.X500NameBuilder(org.bouncycastle.asn1.x500.style.BCStyle.INSTANCE);
        nb.addRDN(org.bouncycastle.asn1.x500.style.BCStyle.CN, commonName);
        if (email != null && !email.isBlank()) {
            nb.addRDN(org.bouncycastle.asn1.x500.style.BCStyle.EmailAddress, email);
        }
        org.bouncycastle.asn1.x500.X500Name dn = nb.build();
        long now = System.currentTimeMillis();
        var builder = new org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(dn,
                java.math.BigInteger.valueOf(now), new java.util.Date(now - 86_400_000L),
                new java.util.Date(now + 5L * 365 * 86_400_000L), dn, kp.getPublic());
        try {
            builder.addExtension(org.bouncycastle.asn1.x509.Extension.keyUsage, true,
                    new org.bouncycastle.asn1.x509.KeyUsage(org.bouncycastle.asn1.x509.KeyUsage.digitalSignature
                            | org.bouncycastle.asn1.x509.KeyUsage.nonRepudiation));
            ContentSigner cs = new JcaContentSignerBuilder("SHA256withRSA").build(kp.getPrivate());
            X509Certificate cert = new JcaX509CertificateConverter().getCertificate(builder.build(cs));
            Certificate[] chain = {cert};
            if (target != null) {
                KeyStore ks = KeyStore.getInstance("PKCS12");
                ks.load(null, null);
                ks.setKeyEntry("signer", kp.getPrivate(), password, chain);
                Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
                try (var out = Files.newOutputStream(tmp)) {
                    ks.store(out, password);
                }
                try {
                    // the private key file is for its owner only
                    Files.setPosixFilePermissions(tmp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // Windows: the user profile folder is private already
                }
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return new SigningIdentity(kp.getPrivate(), chain);
        } catch (org.bouncycastle.operator.OperatorCreationException e) {
            throw new GeneralSecurityException(e.getMessage(), e);
        }
    }

    static String commonName(X509Certificate cert) {
        String dn = cert.getSubjectX500Principal().getName();
        try {
            // a proper RFC 2253 parser: names may contain escaped commas ("Example, Inc.")
            for (javax.naming.ldap.Rdn rdn : new javax.naming.ldap.LdapName(dn).getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType())) {
                    return String.valueOf(rdn.getValue());
                }
            }
        } catch (javax.naming.InvalidNameException e) {
            // fall through
        }
        return dn;
    }
}
