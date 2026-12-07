# PDFx — open source PDF viewer & editor (JavaFX)

A desktop PDF viewer and editor in the spirit of Acrobat Reader, built with JavaFX and Apache PDFBox.

## Run

Requirements: JDK 25 or newer (built and tested with JDK 27). Maven is downloaded automatically by the wrapper.

```bash
./mvnw -q install -DskipTests                                   # build all modules
./mvnw -q -pl pdfx-app exec:exec -Dpdfx.args=/path/to/file.pdf  # run (file is optional)

# or run the built jar (runtime libraries are in pdfx-app/target/lib)
java --enable-native-access=ALL-UNNAMED -jar pdfx-app/target/pdfx-app-0.1.0-SNAPSHOT.jar file.pdf
```

Tests: `./mvnw install` (core, rendering, app and CLI tests).

Command line (after building):

```bash
java -jar pdfx-cli/target/pdfx-cli-0.1.0-SNAPSHOT.jar help
java -jar pdfx-cli/target/pdfx-cli-0.1.0-SNAPSHOT.jar combine out.pdf a.pdf b.pdf
java -jar pdfx-cli/target/pdfx-cli-0.1.0-SNAPSHOT.jar split big.pdf --at 4,10
```

## Sample documents

Home › **Samples** (or Help › Sample Documents) creates ready-made files in *Documents/PDFx Samples*:
three fillable forms (job application, survey, two-page registration), an annual report with contents links,
bookmarks, page labels, tables, charts, images, a landscape page, a hideable layer, an attachment and comments,
a contract, a password-protected copy (password `open`) and a digitally signed copy.
From the command line: `java -jar pdfx-cli/target/pdfx-cli-0.1.0-SNAPSHOT.jar samples <folder>`.

## Features

**Workspace:** welcome screen with recommended tools and recent files · searchable "All tools" catalog and
docked Tools panel (Shift+F4) · ⌘/Ctrl+K command palette · side-panel rail (right by default, configurable)
with remembered widths · Read mode (⌘/Ctrl+Shift+H, Esc to exit) · tab context menu: close others, reopen
closed tab (⌘/Ctrl+Shift+T), show in Finder/Explorer, copy path.

**Safety:** atomic saves · undo/redo keeps working after saving · autosave every minute and crash recovery on
next launch · unsaved-change prompts.

**Edit PDF:** Edit Text tool (click any heading, label or line to change or delete it; same font family,
size, color and position; undoable) · Add Image tool · fill AcroForm fields.

**Organize pages** grid (⌘/Ctrl+Shift+O): multi-select, drag to reorder, rotate, insert, extract, delete.
**Redaction** (mark areas or selected text, then apply; content is permanently removed) · **Sanitize**
(metadata, JavaScript, attachments, comments, bookmarks) · **comment replies** (threads) · split every N
pages / at chosen pages / by bookmarks · combine with one bookmark per file · search as you type (⌘/Ctrl+G).

**Viewing**
- Tabs.
- Virtualized continuous scrolling, which handles thousands of pages.
- Tiled rendering up to 6400% zoom, with HiDPI/Retina support.
- Fit width / fit page / actual size, zoom anchored at the mouse, pinch zoom.
- Single page, continuous, two-page and book layouts.
- View rotation, night mode, dark theme, full screen.
- Thumbnails, bookmarks, links (with a confirmation before opening external URLs), history back/forward.
- Remembers the last viewed page per file.

**Text**
- Select (drag, double-click selects a word, triple-click a line) and copy.
- Find bar.
- Advanced search panel with all results.
- Options: match case, whole words, ignore accents.

**Comments**
- Text markup: highlight, underline, strikethrough, squiggly.
- Sticky notes, text boxes, freehand ink, rectangles, ellipses, lines, arrows, stamps.
- Move, recolor, edit and delete annotations, with full undo/redo.
- Comments panel with a filter.
- Annotations are saved with standard appearance streams, so they show in other viewers.

**Forms**
- Fill AcroForm fields: text, checkboxes, radio buttons, combo boxes, list boxes.
- Highlight fields, reset form, FDF import/export, flatten.

**Fill & Sign / digital signatures**
- Draw a reusable signature and place it on pages.
- Sign with a PKCS#12 digital ID (adbe.pkcs7.detached), or create a self-signed ID.
- Validate signatures: integrity, changes after signing, trust.

**Pages**
- Rotate, delete, insert blank pages, insert pages from another file.
- Drag to reorder in the thumbnails panel.
- Extract, combine files, split.

**Security**
- Open password-protected files.
- AES-256 password protection with permissions; remove security.
- Permission restrictions are honored in the UI.

**Other**
- Print (vector quality).
- Export pages as PNG, or the text as .txt.
- Edit document properties and metadata; view the fonts list; attachments; layers (optional content).

## Architecture

| Module | Contents |
|---|---|
| `pdfx-core` | PDFBox services with no JavaFX dependency: `PdfSession` (a single worker thread per document), geometry, text layer and search, annotations, forms, pages, security, signatures, undo/redo |
| `pdfx-render` | Tile/page rendering with view rotation, render cancellation, LRU byte-bounded cache |
| `pdfx-app` | JavaFX UI: viewport, tools, sidebar panels, dialogs, main window |

Key rules:
- **Threading:** PDFBox objects are only touched on the document's worker thread. The FX thread never blocks on I/O or rendering.
- **Coordinates:** all coordinate conversion goes through `PageGeometry`. A test verifies it against actual PDFBox output for every rotation.
- **Safe saving:** the document is written to a temp file in the same directory, the copy is re-parsed and checked, and only then is it atomically moved over the target.

See [PLAN.md](PLAN.md) for the roadmap.

## Developer aids

`-Dpdfx.snapshot=/tmp/shot.png -Dpdfx.snapshot.exit=true -Dpdfx.snapshot.actions=find:text,page:3,panel:THUMBNAILS`
renders the window to a PNG and quits. Use it for headless UI checks.

## License

Open source. Pick a license before publishing; Apache-2.0 matches PDFBox. All dependencies are permissively licensed: Apache-2.0, MIT, BSD, and GPL with Classpath Exception (OpenJFX).

## Installing on Windows (no `java -jar`)

Build a normal Windows program with Java included (the other computer needs nothing else installed).
Do this **on a Windows PC** (JavaFX is platform-specific), with a JDK 25 or newer:

```bat
installers\windows\package-windows.bat            :: -> target\package\PDFx\PDFx.exe   (portable folder: zip and copy it)
installers\windows\package-windows.bat installer  :: -> target\package\PDFx-0.1.0.exe  (setup with Start menu and desktop
                               ::    shortcuts and "Open PDFs with PDFx"; needs the free WiX Toolset)
```

## Installing on macOS

```bash
installers/mac/package-mac.sh   # -> target/package/PDFx-0.1.0.dmg (open it, drag PDFx to Applications)
```
