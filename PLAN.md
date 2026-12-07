# PDFx plan & status

## Tiers
- **A: Viewer** (Acrobat Reader view features). ✅ Implemented.
- **B: Annotate, fill and sign, organize pages.** ✅ Implemented (see "Next" for gaps).
- **C: Edit** (add text and images, true redaction, OCR, optimize, PDF/A). ⏳ Not started.

## Design decisions (fixed)
- **Stack:** Java 25+, JavaFX, PDFBox 3.0 and Bouncy Castle. Everything is permissively licensed; no AGPL engines such as iText or MuPDF.
- **Threading:** one worker thread per document (`DocumentWorker`) with a priority queue.
  - Priority order: edits, then visible tiles, prefetch, search, thumbnails, then background jobs.
  - Stale renders are cancelled before they run.
- **Geometry:** the `PageGeometry` mapping matches PDFBox's renderer transform exactly; `PageRendererTest` proves it.
- **Loading:** documents up to 768 MB are loaded into memory. This avoids file locks, so saving in place is safe on Windows.
- **Saving:**
  1. Write a temp file in the same directory.
  2. Re-parse it and check it.
  3. Atomically move it over the target.
  4. Keep the in-memory document, so undo history survives the save. Encrypted documents and security changes are re-opened from the new file instead, which resets undo.
- **Annotation display:** annotations are drawn into the page bitmap by PDFBox, with standard appearance streams. Selection handles are JavaFX overlays.
- **Form display:** interactive form widgets are excluded from the bitmap and replaced by live JavaFX controls.

## Done in the "PdfCraft-style" round
Workspace UI (home, tool catalog, Tools panel, command palette, right rail, Read mode, tab menu, reopen closed
tab), Organize grid, split at pages / by bookmarks, combine with bookmark per file, undo after save, autosave +
crash recovery, sanitize, raster redaction, threaded replies, search-as-you-type, thumbnail size, bookmark
filter, `pdfx-cli`.

## Next (by priority)
1. **Save signed documents incrementally.** Today a full save invalidates existing signatures; the user is warned first.
2. **Resize handles for annotations.** Moving works already.
3. **Packaging:** jpackage installers for macOS (.dmg), Windows (.msi) and Linux (.deb/.rpm), with a `.pdf` file association and a macOS "Open With" handler.
4. **Visible digital signature appearance**, plus RFC 3161 timestamps and LTV.
5. **Print dialog options:** page ranges, fit/actual size, and whether to print annotations.
6. **Page operations tidy-up:** fix bookmarks that point at deleted pages; let page labels be edited.
7. **Tier C:**
   - ~~Add text and images~~ ✅ (Text Box tool, Add Image tool).
   - ~~Edit existing text~~ ✅ Edit Text tool: per-run replace/delete with width-preserving removal, matched embedded fonts, undo. Not yet: multi-line reflow, text inside Form XObjects, editing/moving existing images.
   - Vector-preserving redaction (remove only the glyphs and images under the marks; today the whole affected page becomes an image).
   - OCR plugin (Tess4J), already listed as "Planned" in the catalog.
   - Compress/optimize.
8. **i18n:** add `messages_xx.properties` translations.
9. **Accessibility pass**, and TestFX UI tests in CI (GitHub Actions on all 3 OSes).
