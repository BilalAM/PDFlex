package io.github.pdfx.core.document;

import io.github.pdfx.core.geom.PageInfo;
import io.github.pdfx.core.text.PageText;
import io.github.pdfx.core.text.TextExtractor;
import io.github.pdfx.core.undo.Command;
import io.github.pdfx.core.undo.UndoManager;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BooleanSupplier;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One open PDF document plus everything needed to work with it safely.
 *
 * <p>Threading: methods documented as "worker only" must run on {@link #worker()}. Use
 * {@link #submit(int, DocTask)} from other threads. Snapshot accessors ({@link #pages()},
 * {@link #pageVersion(int)}, {@link #generation()}, {@link #permissions()}) are safe from any thread.
 */
public final class PdfSession implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(PdfSession.class);
    /** Files up to this size are loaded into memory; this avoids file locks and makes saving in place safe. */
    private static final long IN_MEMORY_LIMIT = 256L * 1024 * 1024;

    public enum Change { PAGES, PAGE_CONTENT, PAGE_TEXT, FORMS, OUTLINE, METADATA, LAYERS, RELOADED, SAVED }

    /** @param pageIndex affected page for PAGE_CONTENT, otherwise -1 */
    public record ChangeEvent(Change type, int pageIndex) {
    }

    public interface Listener {
        /** Called on the worker thread. */
        void changed(ChangeEvent event);
    }

    @FunctionalInterface
    public interface DocTask<T> {
        T run(PdfSession session) throws Exception;
    }

    public record Permissions(boolean encrypted, boolean owner, boolean canPrint, boolean canCopy, boolean canModify,
                              boolean canAnnotate, boolean canFillForms, boolean canAssemble) {
        public static Permissions of(PDDocument doc) {
            AccessPermission ap = doc.getCurrentAccessPermission();
            return new Permissions(doc.isEncrypted(), ap.isOwnerPermission(), ap.canPrint(), ap.canExtractContent(),
                    ap.canModify(), ap.canModifyAnnotations(), ap.canFillInForm(), ap.canAssembleDocument());
        }
    }

    private final DocumentWorker worker;
    private final UndoManager undoManager = new UndoManager(200);
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong generation = new AtomicLong();
    /** Recently used page texts (a long book's text would not fit in memory all at once). */
    private final Map<Integer, PageText> textCache = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, PageText> eldest) {
            return size() > 160;
        }
    };
    private final Set<COSBase> hiddenAnnotations = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<PDDocument> keepAlive = new ArrayList<>();
    private final Map<String, Object> attributes = new HashMap<>();

    private volatile Path file;
    private volatile List<PageInfo> pages = List.of();
    private volatile AtomicLongArray pageVersions = new AtomicLongArray(0);
    private volatile Permissions permissions;
    private String password;
    /** Password to use when re-opening after save, if security settings changed. */
    private String passwordAfterSave;
    private volatile PDDocument document;
    private PDFRenderer renderer;
    private PDFRenderer previewRenderer;
    private byte[] sourceBytes;
    /** True when the in-memory document was saved without re-opening (its parse source is outdated). */
    private boolean savedInMemory;
    private boolean fullRewriteRequired;
    private boolean closed;

    private PdfSession(Path file, String password) {
        this.file = file;
        this.password = password == null ? "" : password;
        this.worker = new DocumentWorker("pdf-worker-" + file.getFileName());
    }

    /**
     * Opens a document, blocking the caller until it is loaded. Do not call on the UI thread.
     *
     * @throws org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException if a (different) password is needed
     */
    public static PdfSession open(Path file, String password) throws IOException {
        PdfSession session = new PdfSession(file.toAbsolutePath(), password);
        try {
            session.worker.submit(Priority.EDIT, () -> {
                session.load(session.file, session.password);
                return null;
            }).get();
            return session;
        } catch (ExecutionException e) {
            session.worker.close();
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException(cause.getMessage(), cause);
        } catch (InterruptedException e) {
            session.worker.close();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    // ------------------------------------------------------------------ loading

    private void load(Path path, String pwd) throws IOException {
        long size = Files.size(path);
        PDDocument doc;
        if (size <= IN_MEMORY_LIMIT) {
            byte[] bytes = Files.readAllBytes(path);
            doc = Loader.loadPDF(bytes, pwd, null, null, IOUtils.createTempFileOnlyStreamCache());
            sourceBytes = bytes;
        } else {
            doc = Loader.loadPDF(path.toFile(), pwd, IOUtils.createTempFileOnlyStreamCache());
            sourceBytes = null;
        }
        this.document = doc;
        this.password = pwd;
        this.passwordAfterSave = null;
        this.renderer = new PDFRenderer(doc);
        this.renderer.setAnnotationsFilter(a -> !hiddenAnnotations.contains(a.getCOSObject()));
        this.previewRenderer = null;
        this.permissions = Permissions.of(doc);
        this.savedInMemory = false;
        this.fullRewriteRequired = false;
        hiddenAnnotations.clear();
        attributes.clear();
        rebuildPages();
        prepareForms();
        signedHint = isSigned();
    }

    private volatile boolean signedHint;

    /**
     * Fonts for laying out text of this document (its own embedded fonts first), usable from any thread:
     * only the fonts already found on the document thread are used, the document itself is not read.
     */
    public io.github.pdfx.core.content.Fonts fonts() {
        return io.github.pdfx.core.content.Fonts.of(document);
    }

    /** True if the document had digital signatures when it was opened or last saved (any thread). */
    public boolean signedHint() {
        return signedHint;
    }

    private void prepareForms() {
        try {
            io.github.pdfx.core.forms.FormService.prepare(this);
        } catch (RuntimeException e) {
            LOG.warn("cannot read form fields", e);
        }
    }

    private void rebuildPages() {
        int count = document.getNumberOfPages();
        String[] labels = null;
        try {
            PDPageLabels pl = document.getDocumentCatalog().getPageLabels();
            if (pl != null) {
                labels = pl.getLabelsByPageIndices();
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("cannot read page labels", e);
        }
        List<PageInfo> infos = new ArrayList<>(count);
        int i = 0;
        for (PDPage page : document.getPages()) {
            PDRectangle crop = page.getCropBox();
            String label = labels != null && i < labels.length && labels[i] != null ? labels[i] : Integer.toString(i + 1);
            infos.add(new PageInfo(i, crop.getLowerLeftX(), crop.getLowerLeftY(), Math.max(1, crop.getWidth()),
                    Math.max(1, crop.getHeight()), page.getRotation(), label));
            i++;
        }
        this.pages = List.copyOf(infos);
        this.pageVersions = new AtomicLongArray(count);
        textCache.clear();
        generation.incrementAndGet();
    }

    // ------------------------------------------------------------------ accessors

    public DocumentWorker worker() {
        return worker;
    }

    public UndoManager undoManager() {
        return undoManager;
    }

    public Path file() {
        return file;
    }

    public String displayName() {
        return file.getFileName().toString();
    }

    /** Immutable snapshot of page geometry; replaced when pages are added/removed/rotated. */
    public List<PageInfo> pages() {
        return pages;
    }

    public int pageCount() {
        return pages.size();
    }

    /** Changes whenever page structure changes or the document is reloaded. */
    public long generation() {
        return generation.get();
    }

    public long pageVersion(int index) {
        AtomicLongArray v = pageVersions;
        return index >= 0 && index < v.length() ? v.get(index) : -1;
    }

    public Permissions permissions() {
        return permissions;
    }

    /** Worker only. */
    public PDDocument document() {
        worker.checkThread();
        return document;
    }

    /** Worker only. */
    public PDFRenderer renderer() {
        worker.checkThread();
        return renderer;
    }

    /** Worker only. Original file bytes as loaded (null for very large, file-backed documents). */
    /**
     * Worker only. A renderer that draws everything, including the form fields the page view shows as live
     * controls (used for thumbnails, where there are no live controls).
     */
    public PDFRenderer previewRenderer() {
        worker.checkThread();
        if (previewRenderer == null) {
            previewRenderer = new PDFRenderer(document);
        }
        return previewRenderer;
    }

    public byte[] sourceBytes() {
        worker.checkThread();
        return sourceBytes;
    }

    /** Worker only. */
    public PDPage page(int index) {
        worker.checkThread();
        return document.getPage(index);
    }

    /** Worker only. Returns -1 if the page is no longer part of the document. */
    public int indexOf(PDPage page) {
        worker.checkThread();
        return document.getPages().indexOf(page);
    }

    /** Worker only. Text layer of a page, extracted lazily and cached. */
    public PageText pageText(int index) throws IOException {
        worker.checkThread();
        PageText t = textCache.get(index);
        if (t == null) {
            t = TextExtractor.extract(document, index);
            textCache.put(index, t);
        }
        return t;
    }

    /** Worker only. Annotations (by COS object) that the renderer must skip, e.g. form widgets drawn by the UI. */
    public Set<COSBase> hiddenAnnotations() {
        worker.checkThread();
        return hiddenAnnotations;
    }

    /** Worker only. Per-document cache for services; cleared on reload. */
    @SuppressWarnings("unchecked")
    public <T> T attribute(String key, java.util.function.Supplier<T> factory) {
        worker.checkThread();
        return (T) attributes.computeIfAbsent(key, k -> factory.get());
    }

    /** Worker only. */
    public void removeAttribute(String key) {
        worker.checkThread();
        attributes.remove(key);
    }

    /** Worker only. Keeps a document open (e.g. source of imported pages) until this session closes. */
    public void keepAlive(PDDocument other) {
        worker.checkThread();
        keepAlive.add(other);
    }

    /**
     * Worker only. The next save must rewrite the whole file instead of appending a revision, so content
     * removed for privacy (redaction, sanitize) cannot be recovered from an earlier revision.
     */
    public void requireFullRewrite() {
        worker.checkThread();
        this.fullRewriteRequired = true;
    }

    /** Worker only. Sets the password needed to re-open the file after the next save. */
    public void setPasswordAfterSave(String pwd) {
        worker.checkThread();
        this.passwordAfterSave = pwd;
    }

    // ------------------------------------------------------------------ change notification (worker only)

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void pageContentChanged(int index) {
        worker.checkThread();
        AtomicLongArray v = pageVersions;
        if (index >= 0 && index < v.length()) {
            v.incrementAndGet(index);
        }
        fire(new ChangeEvent(Change.PAGE_CONTENT, index));
    }

    /** Call after the page content itself (its text) changed: re-renders and re-extracts the text layer. */
    public void pageTextChanged(int index) {
        worker.checkThread();
        textCache.remove(index);
        AtomicLongArray v = pageVersions;
        if (index >= 0 && index < v.length()) {
            v.incrementAndGet(index);
        }
        fire(new ChangeEvent(Change.PAGE_TEXT, index));
    }

    /** Call after pages were inserted, removed, moved or rotated. */
    public void pagesChanged() {
        worker.checkThread();
        rebuildPages();
        removeAttribute("forms.model");
        prepareForms();
        fire(new ChangeEvent(Change.PAGES, -1));
    }

    /** Call after form fields were added, removed or redesigned: rebuilds the form model. Worker only. */
    public void formsChanged(int pageIndex) {
        worker.checkThread();
        hiddenAnnotations.clear();
        removeAttribute("forms.model");
        prepareForms();
        if (pageIndex >= 0) {
            pageContentChanged(pageIndex);
        }
        fire(new ChangeEvent(Change.FORMS, pageIndex));
    }

    public void changed(Change change) {
        worker.checkThread();
        if (change == Change.LAYERS) {
            generation.incrementAndGet(); // forces re-render of everything
        }
        fire(new ChangeEvent(change, -1));
    }

    private void fire(ChangeEvent e) {
        for (Listener l : listeners) {
            try {
                l.changed(e);
            } catch (RuntimeException ex) {
                LOG.warn("listener failed", ex);
            }
        }
    }

    // ------------------------------------------------------------------ async helpers

    public <T> CompletableFuture<T> submit(int priority, DocTask<T> task) {
        return worker.submit(priority, () -> task.run(this));
    }

    public <T> CompletableFuture<T> submit(int priority, DocTask<T> task, BooleanSupplier stillWanted) {
        return worker.submit(priority, () -> task.run(this), stillWanted);
    }

    /** Executes an undoable command on the worker. */
    public CompletableFuture<Void> execute(Command command) {
        return submit(Priority.EDIT, s -> {
            undoManager.execute(s, command);
            return null;
        });
    }

    public CompletableFuture<Void> undo() {
        return submit(Priority.EDIT, s -> {
            undoManager.undo(s);
            return null;
        });
    }

    public CompletableFuture<Void> redo() {
        return submit(Priority.EDIT, s -> {
            undoManager.redo(s);
            return null;
        });
    }

    // ------------------------------------------------------------------ saving

    /**
     * Worker only. Saves to {@code target} safely: write a temp file in the same directory, verify it can be
     * parsed, then atomically replace the target (keeping the target's permissions; symbolic links are
     * followed). Unchanged documents are copied byte for byte. Encrypted and signed documents are saved as
     * an incremental update, which keeps the existing encryption and keeps signatures valid for the revision
     * they signed. Plain documents stay in memory so undo history survives; others are re-opened.
     *
     * @param incremental force an incremental update (used by signing)
     */
    public void save(Path target, boolean incremental) throws IOException {
        worker.checkThread();
        target = resolveTarget(target);
        Path dir = target.getParent();
        // a short name: long file names must not become too long with the temporary suffix
        Path tmp = dir.resolve(".pdfx-" + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        int expectedPages = document.getNumberOfPages();
        boolean fileBacked = sourceBytes == null;
        if (fullRewriteRequired && !incremental && document.isEncrypted() && passwordAfterSave == null
                && !document.isAllSecurityToBeRemoved()) {
            reapplyProtection();
        }
        String reopen = passwordAfterSave != null ? passwordAfterSave : password;
        boolean securityChange = passwordAfterSave != null || document.isAllSecurityToBeRemoved();
        // Unchanged documents are copied byte for byte (keeps signatures and everything else intact).
        boolean copyAsIs = !incremental && !securityChange && !fileBacked && !undoManager.isDirty();
        // Encrypted documents keep their existing encryption, and signed documents keep their signatures
        // valid, by appending the changes as a new revision (PDFBox tracks every modified object).
        if (!incremental && !copyAsIs && !securityChange && !savedInMemory && !fullRewriteRequired
                && (document.isEncrypted() || isSigned())) {
            incremental = true;
        }
        // Plain in-memory documents are kept so that undo history survives; everything else is re-opened
        // (encryption keys change on save, incremental saves need a fresh parse source).
        boolean keepInMemory = copyAsIs || (!incremental && !fileBacked && !document.isEncrypted()
                && !securityChange);
        try {
            if (copyAsIs) {
                Files.write(tmp, sourceBytes);
            } else if (incremental) {
                try (var out = Files.newOutputStream(tmp)) {
                    document.saveIncremental(out);
                }
            } else {
                document.save(tmp.toFile());
            }
            // Verify the written file before touching the target.
            try (PDDocument check = Loader.loadPDF(tmp.toFile(), reopen)) {
                if (check.getNumberOfPages() != expectedPages) {
                    throw new IOException("Verification failed: expected " + expectedPages + " pages but found "
                            + check.getNumberOfPages());
                }
            }
            copyPermissions(target, tmp);
            if (fileBacked && target.equals(file)) {
                // Windows keeps the source file locked while it is open.
                document.close();
                document = null;
            }
            moveReplacing(tmp, target);
            if (keepInMemory && !copyAsIs && Files.size(target) > IN_MEMORY_LIMIT / 2) {
                // a big file: holding the old and the new bytes would need too much memory; re-open instead
                keepInMemory = false;
            }
            if (keepInMemory) {
                // The document object stays valid, so undo/redo history survives the save.
                this.file = target;
                if (!copyAsIs) {
                    this.sourceBytes = Files.readAllBytes(target);
                    this.savedInMemory = true;
                }
                undoManager.markSaved();
                fire(new ChangeEvent(Change.SAVED, -1));
                return;
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tmp);
            if (document == null) {
                try {
                    load(file, password); // source closed for the move: restore the previous state
                    fire(new ChangeEvent(Change.RELOADED, -1));
                } catch (IOException restore) {
                    e.addSuppressed(restore);
                }
            }
            throw e;
        }
        PDDocument old = document;
        Path oldFile = file;
        try {
            this.file = target;
            load(target, reopen);
        } catch (IOException e) {
            this.file = oldFile;
            if (old != null) {
                // The file was written and verified, but re-opening failed; keep working on the in-memory copy.
                this.document = old;
            } else {
                load(target.equals(oldFile) ? target : oldFile, password);
                fire(new ChangeEvent(Change.RELOADED, -1));
            }
            throw e;
        }
        if (old != null) {
            closeQuietly(old);
        }
        undoManager.reset();
        fire(new ChangeEvent(Change.RELOADED, -1));
    }

    /**
     * Re-encrypts a rewritten file with the same passwords and permissions. Needs the permissions (owner)
     * password; the open password must be empty or equal to it, since it cannot be recovered otherwise.
     */
    private void reapplyProtection() throws IOException {
        if (!permissions.owner()) {
            throw new IOException("To permanently remove content from this protected document, open it with "
                    + "its permissions password.");
        }
        String user = null;
        if (sourceBytes != null) {
            try (PDDocument probe = Loader.loadPDF(sourceBytes, "")) {
                user = "";
            } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
                // a real open password: it cannot be derived from the permissions password
            }
        }
        if (user == null) {
            throw new IOException("This document has an open password that PDFx cannot keep when content is "
                    + "permanently removed. Use Protect to set the passwords again, then save.");
        }
        org.apache.pdfbox.pdmodel.encryption.PDEncryption enc = document.getEncryption();
        AccessPermission ap = new AccessPermission(enc.getPermissions());
        org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy policy =
                new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(password, user, ap);
        policy.setEncryptionKeyLength(256);
        policy.setPreferAES(true);
        document.protect(policy);
        passwordAfterSave = password;
    }

    /** True if the document contains at least one applied digital signature. Worker only. */
    public boolean isSigned() {
        try {
            return !document.getSignatureDictionaries().isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Saves "through" symbolic links (the link stays, its target is updated). */
    private static Path resolveTarget(Path target) throws IOException {
        target = target.toAbsolutePath();
        if (Files.isSymbolicLink(target) && Files.exists(target)) {
            return target.toRealPath();
        }
        return target;
    }

    /** Keeps the access rights of the file being replaced (a private 0600 file must stay private). */
    private static void copyPermissions(Path from, Path to) {
        try {
            if (Files.exists(from)
                    && Files.getFileAttributeView(from, java.nio.file.attribute.PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from));
            }
        } catch (IOException | UnsupportedOperationException e) {
            LOG.debug("could not copy permissions to {}", to, e);
        }
        if (!Files.exists(from)) {
            return;
        }
        // Finder tags, "where from" and other extended attributes, and the creation date, stay with the file
        try {
            var src = Files.getFileAttributeView(from, java.nio.file.attribute.UserDefinedFileAttributeView.class);
            var dst = Files.getFileAttributeView(to, java.nio.file.attribute.UserDefinedFileAttributeView.class);
            if (src != null && dst != null) {
                for (String name : src.list()) {
                    java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(src.size(name));
                    src.read(name, buf);
                    buf.flip();
                    dst.write(name, buf);
                }
            }
            if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac")
                    && Files.isExecutable(Path.of("/usr/bin/xattr"))) {
                copyMacAttributes(from, to); // Java sees only "user." attributes on macOS
            }
        } catch (IOException | RuntimeException e) {
            LOG.debug("could not copy extended attributes to {}", to, e);
        }
        try {
            var created = Files.readAttributes(from, java.nio.file.attribute.BasicFileAttributes.class).creationTime();
            Files.getFileAttributeView(to, java.nio.file.attribute.BasicFileAttributeView.class)
                    .setTimes(null, null, created);
        } catch (IOException | RuntimeException e) {
            LOG.debug("could not keep the creation date of {}", to, e);
        }
    }

    private static void copyMacAttributes(Path from, Path to) throws IOException {
        String names = run("/usr/bin/xattr", from.toString());
        for (String name : names.split("\\R")) {
            name = name.strip();
            if (name.isEmpty()) {
                continue;
            }
            String hex = run("/usr/bin/xattr", "-px", name, from.toString()).replaceAll("\\s", "");
            if (!hex.isEmpty()) {
                run("/usr/bin/xattr", "-wx", name, hex, to.toString());
            }
        }
    }

    private static String run(String... cmd) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] out = p.getInputStream().readAllBytes();
        try {
            p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return p.exitValue() == 0 ? new String(out, java.nio.charset.StandardCharsets.UTF_8) : "";
    }

    private static void moveReplacing(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Worker only. Writes a copy of the current state to {@code target} without changing the session (used
     * by autosave). Encrypted documents are not copied, so no decrypted copy can end up on disk.
     *
     * @return false if the document cannot be copied safely
     */
    public boolean saveCopy(Path target) throws IOException {
        worker.checkThread();
        if (document.isEncrypted() || passwordAfterSave != null || sourceBytes == null) {
            return false;
        }
        Path tmp = target.resolveSibling(".pdfx-" + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
        try {
            document.save(tmp.toFile());
            try {
                Files.setPosixFilePermissions(tmp, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException e) {
                // not a POSIX file system
            }
            moveReplacing(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return true;
    }

    /** Worker only. Re-opens from disk if the parse source is outdated (needed before incremental saves). */
    public void ensureFreshSource() throws IOException {
        worker.checkThread();
        if (savedInMemory) {
            PDDocument old = document;
            load(file, password);
            closeQuietly(old);
            undoManager.reset();
            fire(new ChangeEvent(Change.RELOADED, -1));
        }
    }

    /** Re-reads the file from disk, discarding unsaved changes. */
    public CompletableFuture<Void> revert() {
        return submit(Priority.EDIT, s -> {
            reload();
            return null;
        });
    }

    /** Worker only. Re-reads the file from disk, discarding unsaved changes and the undo history. */
    public void reload() throws IOException {
        worker.checkThread();
        PDDocument old = document;
        load(file, password);
        if (old != null) {
            closeQuietly(old);
        }
        undoManager.reset();
        fire(new ChangeEvent(Change.RELOADED, -1));
    }

    @Override
    public void close() {
        closeAsync();
    }

    public CompletableFuture<Void> closeAsync() {
        synchronized (this) {
            if (closed) {
                return CompletableFuture.completedFuture(null);
            }
            closed = true;
        }
        listeners.clear();
        return worker.shutdown(() -> {
            for (PDDocument d : keepAlive) {
                closeQuietly(d);
            }
            if (document != null) {
                closeQuietly(document);
            }
        });
    }

    private static void closeQuietly(PDDocument d) {
        try {
            d.close();
        } catch (IOException e) {
            LOG.debug("close failed", e);
        }
    }
}
