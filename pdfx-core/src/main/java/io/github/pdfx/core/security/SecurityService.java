package io.github.pdfx.core.security;

import io.github.pdfx.core.document.PdfSession;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;

/** Password protection. Changes take effect when the document is saved. Worker-only. */
public final class SecurityService {

    /**
     * @param userPassword  required to open the document; empty = anyone can open
     * @param ownerPassword required to change permissions; must not be empty
     */
    public record Protection(String userPassword, String ownerPassword, boolean allowPrint, boolean allowCopy,
                             boolean allowModify, boolean allowAnnotate, boolean allowFillForms,
                             boolean allowAssemble) {
    }

    private SecurityService() {
    }

    /** Applies AES-256 encryption on next save. Not undoable (marks the document dirty). */
    public static void protect(PdfSession s, Protection p) throws IOException {
        if (p.ownerPassword() == null || p.ownerPassword().isEmpty()) {
            throw new IllegalArgumentException("An owner (permissions) password is required");
        }
        PDDocument doc = s.document();
        AccessPermission ap = new AccessPermission();
        ap.setCanPrint(p.allowPrint());
        ap.setCanPrintFaithful(p.allowPrint());
        ap.setCanExtractContent(p.allowCopy());
        ap.setCanExtractForAccessibility(true);
        ap.setCanModify(p.allowModify());
        ap.setCanModifyAnnotations(p.allowAnnotate());
        ap.setCanFillInForm(p.allowFillForms());
        ap.setCanAssembleDocument(p.allowAssemble());
        String user = p.userPassword() == null ? "" : p.userPassword();
        StandardProtectionPolicy policy = new StandardProtectionPolicy(p.ownerPassword(), user, ap);
        policy.setEncryptionKeyLength(256);
        policy.setPreferAES(true);
        doc.setAllSecurityToBeRemoved(false);
        doc.protect(policy);
        // re-open with the owner password so the editor keeps full rights
        s.setPasswordAfterSave(p.ownerPassword());
        s.undoManager().irreversibleChange(s);
    }

    /** Removes encryption on next save. Requires the document to be opened with owner rights. */
    public static void removeSecurity(PdfSession s) {
        PDDocument doc = s.document();
        if (!doc.isEncrypted()) {
            return;
        }
        if (!doc.getCurrentAccessPermission().isOwnerPermission()) {
            throw new SecurityException("Open the document with the owner password to remove security");
        }
        doc.setAllSecurityToBeRemoved(true);
        s.setPasswordAfterSave("");
        s.undoManager().irreversibleChange(s);
    }
}
