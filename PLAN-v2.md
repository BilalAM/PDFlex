# PDFx v2 — Acrobat-style editor: plan

Goal: someone who uses Adobe Acrobat should feel little or no difference using PDFx. That means:

- the same window layout and workflow;
- full creation and editing of page content (text, headings, paragraphs, fonts, colours, images, lines and shapes);
- a full form designer;
- everything undoable, and everything saved as standard PDF.

The layout and workflow follow Acrobat's (the global bar, the All tools panel, the floating quick-action toolbar and the navigation pane on the right). The branding stays PDFx's own: no Adobe names, logos, icon artwork or the proprietary Adobe Clean font.

Reference layout (Acrobat, new UI):
- A **global bar** at the top: All tools / Edit / Convert / E-Sign, plus Find, Save, Print and Share.
- **Document tabs**, with a Home tab.
- Left: the **All tools** pane. Picking a category turns it into that tool's own panel, with a Back arrow.
- A **floating quick-action toolbar** inside the document view, on the left: Select, Comment, Highlight, Draw, Text, Fill & Sign, and "⋯" to customise.
- Right: a **navigation pane** with icons for Comments, Thumbnails, Bookmarks, Attachments, Layers, Signatures and Search. It opens a panel beside the page.
- **Page navigation and zoom** in a floating control at the bottom right.
- **Edit** pane:
  - Add content: Text, Image, Link, Shapes.
  - Format text: font, size, colour, B/I/U, lists, alignment, line spacing.
  - Adjust objects: arrange, rotate, flip, crop, replace, align.
  - Page design: Headers & Footers, Watermark, Background, Crop pages.
- **Prepare a form**:
  - Field types: Text field, Check box, Radio button, Dropdown, List box, Button, Signature, Date.
  - Field properties: General, Appearance, Options.

---

## Phase 0: finish the audit fixes (stability first)

The five-area audit found about 80 issues. Each is fixed and checked:

- **Saving and security:** keep encryption and signatures intact (incremental saves); keep file permissions and symlinks; sign failure recovery; signature status; autosave and recovery clean-up; commit a field still being typed in before save or close.
- **Privacy:** redaction removes field values, thumbnails and tag text. Sanitize walks all actions. Both force a full rewrite.
- **Pages:**
  - extract and split write only the selected pages, with their fields;
  - deleting pages removes their bookmarks, links and fields;
  - inherited rotation, size and resources are kept on move, delete and undo;
  - blank pages in rotated sections come out the right way;
  - inserted files bring working fields;
  - page labels are kept up to date;
  - restricted documents are respected.
- **Comments and forms:**
  - the stamp and opacity settings work;
  - checkbox and radio export values;
  - rotated-page text boxes, stamps and images;
  - text box resize, colour undo and callouts;
  - list-box reset, MaxLen, flatten robustness;
  - form thumbnails.
- **Text:**
  - `'` and `"` operators; render mode and Tz kept;
  - Type3 widths;
  - Korean, ligatures and right-to-left text in search;
  - line breaks; leading spaces;
  - fallback fonts for missing glyphs;
  - nested q depth; stroke colour on move;
  - blank runs; stale text selection.
- **UI:**
  - Alt+arrow history, arrow-key nudging, Space on checkboxes;
  - Samples with tabs open; read mode when the last tab closes;
  - panel widths shrinking; scroll restore drift;
  - duplicate tools; palette clicks; recent and starred lists;
  - disabled states; zoom keys; drop feedback;
  - untranslated strings; message keys.
- **CLI:** page lists, unknown options, exit codes, passwords for combine.

Exit criteria: all tests green, plus new regression tests for each confirmed bug.

## Phase 1: Acrobat-style shell (UI rewrite)

New layout. `MainWindow` is split into smaller classes:

| Area | Component | Notes |
|---|---|---|
| Top row | `TabStrip` | **Home** tab plus document tabs with dirty dot and close button; "+" opens a file |
| Global bar | `GlobalBar` | Left: **Menu** (Windows/Linux; native menu bar on macOS), **All tools**, **Edit**, **Convert**, **E-Sign**. Center: document title. Right: **Find text or tools** box, Save, Print, Share (reveal/e-mail) |
| Left | `ToolsPane` | **All tools**: categories with coloured icons and "View more". Picking one shows that tool's **panel** (Back ← All tools). Collapsible to an icon strip |
| Document | `QuickActionBar` | A floating vertical bar on the left of the page (draggable): Select, Comment, Highlight, Draw, Add text, Fill & Sign, and ⋯ to customise (add, remove, reorder, saved in prefs) |
| Right | `NavPane` | Icon rail: Comments, Thumbnails, Bookmarks, Attachments, Layers, Signatures, Search. Clicking one opens a panel with a header (title, panel ⋯ menu, close). Clicking the same icon closes it. The width is remembered (saved only on drag) |
| Bottom-right | `PageControls` | Floating: page `[ n ] / N`, ▲ ▼, zoom −/+ , zoom % menu (fit page, fit width, 50–400%), page display menu (single, continuous, two-up), rotate view |
| Home | `HomeView` | Left nav (Home, Recent, Starred, Samples). **Recommended tools** cards (Edit, Comment, Combine, Prepare a form, Fill & Sign, Organize, Protect, Create). **Recent files** table (thumbnail, name, opened, size, star) |

Visual language: a neutral, light, Acrobat-like scheme.
- Colours: background #F5F5F5, panels #FFFFFF, borders #E1E1E1, text #222, secondary text #6E6E6E, accent #1473E6 (primary buttons, selection, focus rings), and the PDFx red only for the brand mark.
- Font: the system font (SF Pro / Segoe UI), 13 px base.
- Icons: monochrome outline icons (#4B4B4B) in bars, and coloured round-square icons for tools in All tools.
- States: hover is light grey, the active tool is a blue tint with a blue icon, and a 2 px blue focus ring for keyboard use.
- A dark theme with the same structure.

Tool panels (left pane), one per category. Every action in the current catalog is mapped into one of them:
- **Comment**:
  - Tools: sticky note, highlight, underline, strikethrough, text comment, text box, callout, draw, eraser, shapes, stamps, attach file.
  - Below the tools: the list of comments.
- **Edit**:
  - Add content: Text, Image, Link, Shapes, Headings.
  - Format text: font, size, colour, B/I/U, lists, alignment, spacing.
  - Adjust objects.
  - Page design: Header & footer, Watermark, Background, Page numbers, Crop pages.
- **Prepare a form**: field tools, field list, and the properties of the selected field.
- **Fill & Sign**: fill text, ✓, ✕, ●, date, my signature and initials, digital signature, validate.
- **Organize pages**: opens the full-window organizer with a thumbnail grid: rotate, delete, insert, extract, split, replace, reorder by drag.
- **Combine files** (dialog), **Protect** (password, remove, permissions), **Redact** (mark, apply, find and redact, sanitize), **Convert/Export** (images, text, Word-like text), **Create PDF** (blank, from images, from text file), **Compress** (planned), **Scan & OCR** (planned).

Keyboard shortcuts match Acrobat's defaults:
- Cmd/Ctrl+0 fit page, +1 actual size, +2 fit width, +/− zoom.
- Cmd+F find, Shift+Cmd+F advanced search, Shift+Cmd+N go to page.
- Cmd+L full screen, Cmd+H read mode.
- Cmd+Shift+Plus/Minus rotate view.
- Home/End/PgUp/PgDn page navigation.

## Phase 2: Edit PDF, with full creation and editing of page content

### Core (`io.github.pdfx.core.content`)
- **`FontCatalog`**: finds installed TrueType/OpenType fonts (macOS, Windows and Linux font folders), grouped by family with regular, bold, italic and bold-italic styles. It lists families for the font menu and embeds them as subset Type0 fonts. It falls back to Unicode fonts (Arial Unicode, Noto, DejaVu) for missing characters and to the standard 14 fonts.
- **`TextStyle`**: font family, size, colour, bold, italic, underline, strikethrough, character spacing.
- **`ParagraphStyle`**: alignment (left, center, right, justify), line spacing, space before and after, indent, list (none, bullet, numbered).
- **Style presets**: Title 28, Heading 1 22, Heading 2 18, Heading 3 15, Body 11, Caption 9, Quote. Presets are editable and saved in preferences.
- **`TextBlock`**: a box (x, y, width) with paragraphs, made of spans, each with its own style.
- **`TextLayout`**: line breaking with real font measurements; alignment and justification; list markers; underline and strikethrough; automatic height.
- **`BlockWriter`**: writes a block into the page content as standard PDF text:
  - The block is wrapped in marked content: `/PDFxBlock <</Data (json)>> BDC q … Q EMC`.
  - So PDFx can re-open the block later as an editable unit (edit text, restyle, move, resize, delete).
  - Other viewers just see normal text.
- **`BlockService`** commands: add, update, move or resize, delete, change layer order. All are undoable through page content snapshots.
- **Existing (third-party) text**:
  - `ParagraphDetector` groups lines into paragraph blocks (same font, left edge and line spacing), the way Acrobat shows boxes around paragraphs.
  - Editing such a block turns it into a PDFx block: the original text is removed and a new block is laid out in the closest matching font. The text then reflows on resize.
  - Single-line edits keep using the current in-place editing, which preserves the original font where possible.
- **Images and objects**: add an image as page content, replace, crop (clip), rotate 90° or by any angle, flip, arrange (bring to front, send to back), align (left, center, right, top, middle, bottom), delete, copy and paste.
- **Shapes and lines** as page content: line, arrow, rectangle (with rounded corners), ellipse, polygon. Each has stroke colour and width, dash pattern, fill colour and opacity.
- **Links**: draw a rectangle, then link to a page or a web address. Edit and remove.
- **Page design**, each one updatable and removable:
  - Header & footer: left, centre and right text, with page numbers ("Page {n} of {N}"), date, file name, font, margins and page range. Written as `/Artifact /Pagination`.
  - Watermark: text or image, font, size, colour, opacity, rotation, position, in front of or behind the content, page range. Written as `/Artifact /Watermark`, the same structure Acrobat uses.
  - Background: colour or image.
  - Page numbers (a header/footer preset).
  - Crop pages: draw or enter margins; apply to some or all pages.

### UI
- In Edit mode, every text block and image gets a thin outline. Hovering highlights it. Clicking selects it: as in Acrobat, a selected box turns blue and gets a rotation handle at the top, plus eight resize handles. With Add Content › Text, clicking empty space starts a new box with a blinking cursor. Clicking outside a box applies the change. Dragging moves it with alignment guides that snap to the page center, margins and other blocks. Arrow keys nudge it (Shift for larger steps).
- **Text editor**: a rich-text editing overlay drawn at true size and zoom:
  - a caret, selection, typing, and copy/paste of plain or styled text;
  - per-selection styling: font, size, colour, B/I/U;
  - per-paragraph styling: alignment, list, preset;
  - Esc or a click outside commits the block.
- **Edit panel** (left pane), which follows the current selection:
  - **Add content**: Text, Image, Link, Shapes ▸ and Headings ▸ (Title, H1, H2, H3, Body), each one click.
  - **Format text** (enabled while text is selected):
    - font family (searchable; each family shown in its own font) and size;
    - colour (swatches plus a picker);
    - B, I, U and S;
    - alignment, line spacing, character spacing;
    - bullet and numbered lists; indent and outdent;
    - preset style.
  - **Adjust objects** (enabled while an object is selected): arrange, align, rotate, flip, crop, replace image, opacity, stroke and fill.
  - **Page design**: Header & footer, Watermark, Background, Page numbers, Crop pages.

## Phase 3: Prepare a form

- **Core `FormDesignService`**: create fields with correct widgets and appearances:
  - text field: single line, multi-line, password, comb, max length;
  - check box with style (check, circle, cross, square, star, diamond) and export value;
  - radio group (same name, different values);
  - dropdown (editable or not) and list box (multi-select), with items and export values;
  - push button (label; reset form or open URL);
  - signature field;
  - date field (a text field with a date format; simple built-in validation in PDFx).
  - The form's default font resources (Helvetica and ZapfDingbats) are set up if missing.
  - Fields can be renamed, moved, resized, duplicated, deleted, aligned and given a tab order.
  - Every operation is an undoable command.
- **UI**:
  - In form design mode all fields show as labelled boxes with handles.
  - Field tools sit in the left panel and the quick bar; click to place a default size or drag to size.
  - Double-click a field, or right-click › Properties, to open the **Field properties** panel:
    - General: name, tooltip, required, read-only, visible or hidden.
    - Appearance: border colour, fill colour, font, size, text colour.
    - Options, by field type: default value; multi-line, scroll, max characters, comb; items with export values and sorting; check style and export value; button label and action.
    - Format: none, number, date (with pattern), percentage.
  - A **Preview** toggle switches between filling in and designing.
  - **Auto-detect fields**: find underscore lines and empty boxes and offer fields for them (heuristic, user confirms).

## Phase 4: Create PDF

- **New blank document**: page size (A4, Letter, Legal, A3, A5, custom), orientation and page count. Opens straight into Edit mode.
- **From images**: one image per page, fitted or at its original size, with optional margins.
- **From a text or Markdown file**: laid out with the presets (headings, paragraphs, lists) using `TextLayout`.
- **From the clipboard**: an image or text.
- Reachable from Home (Create card), File › New, and All tools › Create PDF.

## Phase 5: Comment tools at Acrobat's level

- **Text boxes and callouts** with font, size, colour, bold/italic, border and fill.
- **Comment properties panel**: colour, opacity, line width and style, author, subject, status, lock.
- **Eraser** for drawings; polygon, cloud and polyline shapes.
- **Comments panel**:
  - filter by type, author, page and status; sort; search;
  - reply inline; mark as checked;
  - summarise or export comments to text.

## Phase 6: Polish and parity

- Preferences laid out like Acrobat's categories: General, Page display, Commenting, Documents, Forms, Security, Signatures.
- Remember view settings per document and the last tool; panel prefs.
- **Accessibility**: keyboard focus everywhere, screen-reader labels, high-contrast support.
- **Performance**: stop editing from re-rendering whole pages; incremental text caches.

## Verification (every phase)

- **Unit tests** for every core service: layout measurements, round trip (write, reopen, extract, compare), undo/redo, rotated pages, encrypted and signed files.
- **Screenshot checks** of every screen and tool panel at 1280×800 and 2560×1440, in light and dark themes, using DevSnapshot actions.
- **Interoperability**: files reopen in PDFBox, and their text extracts correctly.
- The full `mvn install` stays green.

## Known limits (stated honestly)

- Office conversions (Word, Excel, PowerPoint) and OCR need external engines. They stay marked "Planned".
- Editing text in a font that is not installed falls back to the closest installed font. Acrobat does the same, but can draw on more bundled fonts.
- A paragraph reflowed from a third-party PDF is rebuilt as a PDFx block, so very complex typography, such as vertical CJK text or ligature-heavy fonts, may differ slightly.

---

## Status (2026-12-02)

| Phase | State |
|---|---|
| 0: audit fixes | **Done**: the confirmed bugs from the five-area audit are fixed, with regression tests (`AuditRegressionTest`, `SearchFoldTest`, CLI tests) |
| 1: Acrobat-style window | **Done**: tab strip with Home, global bar (All tools, Edit, Convert, E-Sign, Find, Save, Print, Share), All tools pane with tool panels, floating quick tools (customizable), right navigation rail with titled panels, floating page/zoom controls, toasts, resizable panels without drift |
| 2: Edit PDF | **Mostly done**: text boxes, headings and paragraphs as real page content (installed fonts, size, colour, B/I/U/S, alignment and justify, bullets and numbers, line spacing, style presets), images as content, lines, arrows, rectangles and ellipses, select, move, resize, nudge, duplicate, front/back, delete; Edit panel; page design (header & footer, page numbers, watermark, background, crop, remove) |
| 3: Prepare a form | **Mostly done**: text, check box, radio group, dropdown, list box, button, signature, date (calendar picker); design view; move, resize, delete; properties dialog (General / Appearance / Options) |
| 4: Create PDF | **Done**: blank PDF (size, orientation, pages), from images, from a text or Markdown file; untitled documents ask where to save |
| 5: Comments polish | Open |
| 6: Polish and parity | Partly |

Still open:
- Reflowing a paragraph of **existing** (third-party) text as one block; today a line is edited in place in its original font.
- Per-character styling inside one paragraph (styles apply per paragraph).
- A rotation handle for objects.
- An Add Link tool.
- Automatic field detection and tab order.
- Formatting in comment text boxes, and comment filters.
- Office conversion and OCR, which need external engines.
