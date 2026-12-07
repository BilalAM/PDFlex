package io.github.pdfx.app.tools;

import io.github.pdfx.core.content.Block;
import io.github.pdfx.core.content.Face;
import io.github.pdfx.core.content.Paragraph;
import io.github.pdfx.core.content.TextLayout;
import io.github.pdfx.core.content.TextStyle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.InputMethodRequests;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.Line;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextBoundsType;
import javafx.scene.transform.Scale;
import javafx.util.Duration;

/**
 * The in-place rich text editor for text blocks and page paragraphs. It lays the text out with the same
 * layout and font measurements as the PDF that will be written (the document's own fonts where possible),
 * so lines break, justify and indent on screen exactly as they will on the page. Every character keeps
 * its own style. Supports typing (also with input methods), Tab, deleting, Enter, arrows with word and
 * line jumps, Home/End, selection with Shift and the mouse, select all, copy/cut/paste, undo/redo, and
 * Cmd/Ctrl+B/I/U. Esc or a click elsewhere finishes editing.
 */
public final class RichTextEditor extends Region {

    /** A paragraph being edited: text, one style per character, line-break hints, and its settings. */
    private static final class Para {
        final StringBuilder text = new StringBuilder();
        final List<TextStyle> styles = new ArrayList<>();
        /** True where the original text started a new line (kept while the text around is unchanged). */
        final List<Boolean> breaks = new ArrayList<>();
        Paragraph template;

        Para(Paragraph p) {
            template = p;
            text.append(p.text());
            for (int i = 0; i < p.text().length(); i++) {
                styles.add(p.styleAt(i));
                breaks.add(p.breaks().contains(i));
            }
        }

        Para copy() {
            Para c = new Para(template.withText(""));
            c.template = template;
            c.text.append(text);
            c.styles.addAll(styles);
            c.breaks.addAll(breaks);
            return c;
        }

        TextStyle styleAt(int i) {
            if (styles.isEmpty()) {
                return template.style();
            }
            return styles.get(Math.max(0, Math.min(i, styles.size() - 1)));
        }

        Paragraph toParagraph() {
            String t = text.toString();
            TextStyle base = styles.isEmpty() ? template.style() : mostUsed();
            List<Paragraph.Span> spans = new ArrayList<>();
            int i = 0;
            while (i < t.length()) {
                TextStyle s = styles.get(i);
                int j = i + 1;
                while (j < t.length() && styles.get(j).equals(s)) {
                    j++;
                }
                if (!s.equals(base)) {
                    spans.add(new Paragraph.Span(i, j, s));
                }
                i = j;
            }
            List<Integer> bs = new ArrayList<>();
            for (int k = 0; k < breaks.size(); k++) {
                if (breaks.get(k)) {
                    bs.add(k);
                }
            }
            return template.with(t, base, spans, bs);
        }

        private TextStyle mostUsed() {
            java.util.Map<TextStyle, Integer> count = new java.util.HashMap<>();
            for (int i = 0; i < styles.size(); i++) {
                if (text.charAt(i) != ' ' && text.charAt(i) != '\t') {
                    count.merge(styles.get(i), 1, Integer::sum);
                }
            }
            if (count.isEmpty()) {
                return styles.get(0);
            }
            return count.entrySet().stream().max(java.util.Map.Entry.comparingByValue()).get().getKey();
        }
    }

    /** Text, caret and selection, for undo. */
    private record State(List<Para> paras, int caretPara, int caretOff, int anchorPara, int anchorOff) {
    }

    private final Block block;
    private final double scale;
    private final TextLayout.Faces faces;
    private final List<Para> paras = new ArrayList<>();
    private final Pane background = new Pane();
    private final Pane content = new Pane();
    private final Pane overlay = new Pane();
    private final Line caret = new Line();
    private final Timeline blink;
    private TextLayout.Result result = new TextLayout.Result(List.of(), 0);
    private int caretPara;
    private int caretOff;
    private int anchorPara;
    private int anchorOff;
    /** Style for the next typed characters (set by format changes without a selection). */
    private TextStyle typing;
    private final Runnable onDone;
    private Consumer<Paragraph> onCaretStyle = p -> { };
    private final Deque<State> undo = new ArrayDeque<>();
    private final Deque<State> redo = new ArrayDeque<>();
    private String lastEdit = "";
    private long lastEditTime;
    /** Areas (editor coordinates) that must be covered: where the original text was. */
    private final List<double[]> masks = new ArrayList<>();

    RichTextEditor(Block block, double scale, TextLayout.Faces faces, Runnable onDone) {
        this.block = block;
        this.scale = scale;
        this.faces = faces;
        this.onDone = onDone;
        getStyleClass().add("rich-editor");
        for (Paragraph p : block.paragraphs()) {
            paras.add(new Para(p));
        }
        if (paras.isEmpty()) {
            paras.add(new Para(Paragraph.of("", EditStyle.get().textStyle())));
        }
        caretPara = paras.size() - 1;
        caretOff = paras.get(caretPara).text.length();
        anchorPara = caretPara;
        anchorOff = caretOff;
        background.setMouseTransparent(true);
        background.setManaged(false);
        content.setMouseTransparent(true);
        content.setManaged(false);
        overlay.setMouseTransparent(true);
        overlay.setManaged(false);
        caret.getStyleClass().add("rich-caret");
        getChildren().addAll(background, content, overlay);
        setFocusTraversable(true);
        setCursor(Cursor.TEXT);
        blink = new Timeline(new KeyFrame(Duration.millis(530), e -> caret.setVisible(!caret.isVisible())));
        blink.setCycleCount(Timeline.INDEFINITE);
        focusedProperty().addListener((o, a, b) -> {
            if (b) {
                blink.play();
            } else {
                blink.stop();
                caret.setVisible(false);
            }
        });
        addEventHandler(KeyEvent.KEY_PRESSED, this::keyPressed);
        addEventHandler(KeyEvent.KEY_TYPED, this::keyTyped);
        addEventHandler(MouseEvent.MOUSE_PRESSED, this::mousePressed);
        addEventHandler(MouseEvent.MOUSE_DRAGGED, this::mouseDragged);
        // typing with an input method (Chinese, Japanese, Korean ...): the committed text is inserted
        setInputMethodRequests(new InputMethodRequests() {
            @Override
            public Point2D getTextLocation(int offset) {
                double[] c = caretPoint();
                return localToScreen(c[0], c[2]);
            }

            @Override
            public int getLocationOffset(int x, int y) {
                return 0;
            }

            @Override
            public void cancelLatestCommittedText() {
            }

            @Override
            public String getSelectedText() {
                return selectedText();
            }
        });
        setOnInputMethodTextChanged(this::inputMethod);
        render();
    }

    /** Called with the formatting at the caret whenever it moves (the Edit panel shows it). */
    void setOnCaretStyle(Consumer<Paragraph> c) {
        this.onCaretStyle = c;
        fireCaretStyle();
    }

    /** Covers an area (editor coordinates, px) with the page colour: where the edited text was drawn. */
    void addMask(double x, double y, double w, double h) {
        masks.add(new double[] {x, y, w, h});
        render();
    }

    /** Puts the caret at a point (editor coordinates, px), e.g. where the user clicked to start editing. */
    void placeCaret(double x, double y) {
        int[] h = hit(x, y);
        if (h != null) {
            caretPara = anchorPara = h[0];
            caretOff = anchorOff = h[1];
            typing = null;
            render();
        }
    }

    /** The block with the edited text and formatting. */
    Block toBlock() {
        List<Paragraph> ps = new ArrayList<>();
        for (Para p : paras) {
            ps.add(p.toParagraph());
        }
        return block.withParagraphs(ps);
    }

    String plainText() {
        List<String> l = new ArrayList<>();
        for (Para p : paras) {
            l.add(p.text.toString());
        }
        return String.join("\n", l);
    }

    // ------------------------------------------------------------------ undo

    private void remember(String kind) {
        long now = System.currentTimeMillis();
        // consecutive typing (or deleting) is one step, as in word processors
        if (kind.equals(lastEdit) && ("type".equals(kind) || "delete".equals(kind)) && now - lastEditTime < 1500
                && !undo.isEmpty()) {
            lastEditTime = now;
            return;
        }
        lastEdit = kind;
        lastEditTime = now;
        undo.push(snapshot());
        if (undo.size() > 200) {
            undo.removeLast();
        }
        redo.clear();
    }

    private State snapshot() {
        List<Para> copy = new ArrayList<>();
        for (Para p : paras) {
            copy.add(p.copy());
        }
        return new State(copy, caretPara, caretOff, anchorPara, anchorOff);
    }

    private void restore(State s) {
        paras.clear();
        for (Para p : s.paras()) {
            paras.add(p.copy());
        }
        caretPara = s.caretPara();
        caretOff = s.caretOff();
        anchorPara = s.anchorPara();
        anchorOff = s.anchorOff();
        typing = null;
        lastEdit = "";
        render();
    }

    /** Undoes the last change in the editor; false if there is nothing to undo. */
    boolean undo() {
        if (undo.isEmpty()) {
            return false;
        }
        redo.push(snapshot());
        restore(undo.pop());
        return true;
    }

    boolean redo() {
        if (redo.isEmpty()) {
            return false;
        }
        undo.push(snapshot());
        restore(redo.pop());
        return true;
    }

    // ------------------------------------------------------------------ formatting

    private boolean hasSelection() {
        return caretPara != anchorPara || caretOff != anchorOff;
    }

    /** Start (para, offset) and end of the selection, in document order. */
    private int[] range() {
        boolean caretFirst = caretPara < anchorPara || (caretPara == anchorPara && caretOff < anchorOff);
        return caretFirst ? new int[] {caretPara, caretOff, anchorPara, anchorOff}
                : new int[] {anchorPara, anchorOff, caretPara, caretOff};
    }

    /** Changes the style of the selected characters, or of the next typed ones if nothing is selected. */
    void applyStyle(UnaryOperator<TextStyle> f) {
        if (!hasSelection() && insideWord()) {
            // as in word processors: with the caret inside a word, the word changes
            remember("format");
            int[] w = wordAt(caretPara, caretOff);
            Para p = paras.get(caretPara);
            for (int i = w[0]; i < w[1]; i++) {
                p.styles.set(i, f.apply(p.styles.get(i)));
            }
            render();
            return;
        }
        if (!hasSelection()) {
            typing = f.apply(typing != null ? typing : styleBeforeCaret());
            if (paras.get(caretPara).text.isEmpty()) {
                // an empty paragraph: its look is the typing style
                Para p = paras.get(caretPara);
                p.template = p.template.withStyle(typing);
            }
            render();
            return;
        }
        remember("format");
        int[] r = range();
        for (int pi = r[0]; pi <= r[2]; pi++) {
            Para p = paras.get(pi);
            int a = pi == r[0] ? r[1] : 0;
            int b = pi == r[2] ? r[3] : p.text.length();
            for (int i = a; i < b; i++) {
                p.styles.set(i, f.apply(p.styles.get(i)));
            }
        }
        render();
    }

    /** Changes paragraph settings (alignment, list, spacing, preset) of the paragraphs touched. */
    void applyParagraph(UnaryOperator<Paragraph> f) {
        remember("paragraph");
        int[] r = range();
        for (int pi = r[0]; pi <= r[2]; pi++) {
            Para p = paras.get(pi);
            Paragraph before = p.toParagraph();
            Paragraph after = f.apply(before);
            p.template = after;
            if (!after.style().equals(before.style())) {
                // the change set a new base style (e.g. a heading preset): it applies to every character
                for (int i = 0; i < p.styles.size(); i++) {
                    p.styles.set(i, after.styleAt(i));
                }
            }
            if (after.lineSpacing() != before.lineSpacing() || after.align() != before.align()
                    || after.list() != before.list() || !after.style().equals(before.style())) {
                // the original line breaks no longer apply
                java.util.Collections.fill(p.breaks, false);
            }
        }
        render();
    }

    private boolean insideWord() {
        String t = paras.get(caretPara).text.toString();
        return caretOff > 0 && caretOff < t.length() && Character.isLetterOrDigit(t.charAt(caretOff - 1))
                && Character.isLetterOrDigit(t.charAt(caretOff));
    }

    private int[] wordAt(int para, int off) {
        String t = paras.get(para).text.toString();
        int a = off;
        int b = off;
        while (a > 0 && Character.isLetterOrDigit(t.charAt(a - 1))) {
            a--;
        }
        while (b < t.length() && Character.isLetterOrDigit(t.charAt(b))) {
            b++;
        }
        return new int[] {a, b};
    }

    private TextStyle styleBeforeCaret() {
        Para p = paras.get(caretPara);
        return p.text.isEmpty() ? p.template.style() : p.styleAt(caretOff - 1);
    }

    private void fireCaretStyle() {
        Para p = paras.get(caretPara);
        TextStyle s = typing != null ? typing : styleBeforeCaretOrSelection();
        onCaretStyle.accept(p.template.withStyle(s));
    }

    // ------------------------------------------------------------------ editing

    private void deleteSelection() {
        if (!hasSelection()) {
            return;
        }
        int[] r = range();
        Para first = paras.get(r[0]);
        Para last = paras.get(r[2]);
        String tail = last.text.substring(r[3]);
        List<TextStyle> tailStyles = new ArrayList<>(last.styles.subList(r[3], last.styles.size()));
        List<Boolean> tailBreaks = new ArrayList<>(last.breaks.subList(r[3], last.breaks.size()));
        first.text.setLength(r[1]);
        first.styles.subList(r[1], first.styles.size()).clear();
        first.breaks.subList(r[1], first.breaks.size()).clear();
        first.text.append(tail);
        first.styles.addAll(tailStyles);
        first.breaks.addAll(tailBreaks);
        for (int pi = r[2]; pi > r[0]; pi--) {
            paras.remove(pi);
        }
        caretPara = anchorPara = r[0];
        caretOff = anchorOff = r[1];
    }

    private void insert(String s) {
        remember(s.contains("\n") || s.length() > 1 ? "paste" : "type");
        deleteSelection();
        TextStyle st = typing != null ? typing : styleBeforeCaret();
        String[] parts = s.replace("\r", "").split("\n", -1);
        for (int k = 0; k < parts.length; k++) {
            if (k > 0) {
                splitParagraph();
            }
            Para p = paras.get(caretPara);
            p.text.insert(caretOff, parts[k]);
            for (int i = 0; i < parts[k].length(); i++) {
                p.styles.add(caretOff + i, st);
                p.breaks.add(caretOff + i, false);
            }
            caretOff += parts[k].length();
        }
        anchorPara = caretPara;
        anchorOff = caretOff;
        render();
    }

    private void splitParagraph() {
        Para p = paras.get(caretPara);
        Para next = new Para(p.template.withText(""));
        next.template = p.template.withText("").withStyle(p.styleAt(Math.max(0, caretOff - 1)));
        next.text.append(p.text.substring(caretOff));
        next.styles.addAll(p.styles.subList(caretOff, p.styles.size()));
        next.breaks.addAll(p.breaks.subList(caretOff, p.breaks.size()));
        if (!next.breaks.isEmpty()) {
            next.breaks.set(0, false);
        }
        p.text.setLength(caretOff);
        p.styles.subList(caretOff, p.styles.size()).clear();
        p.breaks.subList(caretOff, p.breaks.size()).clear();
        if (next.template.firstIndent() < 0 && next.text.indexOf("\t") < 0) {
            // a new item after a numbered line: no number of its own, so no hanging first line
            next.template = next.template.withIndents(next.template.indent(), 0, next.template.tabs());
        }
        paras.add(caretPara + 1, next);
        caretPara++;
        caretOff = 0;
    }

    private void backspace() {
        remember("delete");
        if (hasSelection()) {
            deleteSelection();
        } else if (caretOff > 0) {
            Para p = paras.get(caretPara);
            int n = Character.isLowSurrogate(p.text.charAt(caretOff - 1)) && caretOff > 1 ? 2 : 1;
            p.text.delete(caretOff - n, caretOff);
            p.styles.subList(caretOff - n, caretOff).clear();
            p.breaks.subList(caretOff - n, caretOff).clear();
            caretOff -= n;
        } else if (caretPara > 0) {
            Para prev = paras.get(caretPara - 1);
            Para p = paras.remove(caretPara);
            caretPara--;
            caretOff = prev.text.length();
            prev.text.append(p.text);
            prev.styles.addAll(p.styles);
            prev.breaks.addAll(p.breaks);
        }
        anchorPara = caretPara;
        anchorOff = caretOff;
        render();
    }

    private void deleteForward() {
        remember("delete");
        if (hasSelection()) {
            deleteSelection();
        } else {
            Para p = paras.get(caretPara);
            if (caretOff < p.text.length()) {
                int n = Character.isHighSurrogate(p.text.charAt(caretOff)) && caretOff + 1 < p.text.length() ? 2 : 1;
                p.text.delete(caretOff, caretOff + n);
                p.styles.subList(caretOff, caretOff + n).clear();
                p.breaks.subList(caretOff, caretOff + n).clear();
            } else if (caretPara < paras.size() - 1) {
                Para next = paras.remove(caretPara + 1);
                p.text.append(next.text);
                p.styles.addAll(next.styles);
                p.breaks.addAll(next.breaks);
            }
        }
        anchorPara = caretPara;
        anchorOff = caretOff;
        render();
    }

    private String selectedText() {
        if (!hasSelection()) {
            return "";
        }
        int[] r = range();
        StringBuilder sb = new StringBuilder();
        for (int pi = r[0]; pi <= r[2]; pi++) {
            Para p = paras.get(pi);
            int a = pi == r[0] ? r[1] : 0;
            int b = pi == r[2] ? r[3] : p.text.length();
            if (pi > r[0]) {
                sb.append('\n');
            }
            sb.append(p.text, a, b);
        }
        return sb.toString();
    }

    private void inputMethod(InputMethodEvent e) {
        String committed = e.getCommitted();
        if (committed != null && !committed.isEmpty()) {
            insert(committed);
        }
        e.consume();
    }

    // ------------------------------------------------------------------ keyboard

    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase().contains("mac");

    private void keyPressed(KeyEvent e) {
        boolean shortcut = e.isShortcutDown();
        boolean shift = e.isShiftDown();
        // word jumps: Option (macOS) or Ctrl (Windows, Linux) with the arrows
        boolean word = MAC ? e.isAltDown() : e.isControlDown();
        // line / document jumps on macOS: Cmd with the arrows
        boolean lineJump = MAC && e.isMetaDown();
        KeyCode c = e.getCode();
        boolean handled = true;
        if (shortcut && c == KeyCode.A) {
            selectAll();
        } else if (shortcut && (c == KeyCode.C || c == KeyCode.X)) {
            ClipboardContent cc = new ClipboardContent();
            cc.putString(selectedText());
            Clipboard.getSystemClipboard().setContent(cc);
            if (c == KeyCode.X && hasSelection()) {
                remember("cut");
                deleteSelection();
                render();
            }
        } else if (shortcut && c == KeyCode.V) {
            String s = Clipboard.getSystemClipboard().getString();
            if (s != null) {
                insert(s);
            }
        } else if (shortcut && c == KeyCode.Z) {
            if (shift) {
                redo();
            } else {
                undo();
            }
        } else if (shortcut && c == KeyCode.Y) {
            redo();
        } else if (shortcut && (c == KeyCode.B || c == KeyCode.I || c == KeyCode.U)) {
            // toggled here directly: going through the Edit panel would do nothing when its button already
            // shows the new state (a selection that starts in plain and ends in bold text)
            TextStyle at = styleBeforeCaretOrSelection();
            boolean on = c == KeyCode.B ? !at.bold() : c == KeyCode.I ? !at.italic() : !at.underline();
            applyStyle(st -> c == KeyCode.B ? st.withBold(on) : c == KeyCode.I ? st.withItalic(on) : st.withUnderline(on));
        } else if (lineJump && (c == KeyCode.LEFT || c == KeyCode.RIGHT)) {
            lineEdge(c == KeyCode.RIGHT, shift);
        } else if ((lineJump && c == KeyCode.UP) || (e.isControlDown() && c == KeyCode.HOME)) {
            caretPara = 0;
            caretOff = 0;
            afterMove(shift);
        } else if ((lineJump && c == KeyCode.DOWN) || (e.isControlDown() && c == KeyCode.END)) {
            caretPara = paras.size() - 1;
            caretOff = paras.get(caretPara).text.length();
            afterMove(shift);
        } else if (word && (c == KeyCode.LEFT || c == KeyCode.RIGHT)) {
            wordJump(c == KeyCode.RIGHT ? 1 : -1, shift);
        } else {
            switch (c) {
                case ESCAPE -> onDone.run();
                case BACK_SPACE -> backspace();
                case DELETE -> deleteForward();
                case ENTER -> insert("\n");
                case TAB -> insert("\t");
                case LEFT -> move(-1, shift);
                case RIGHT -> move(1, shift);
                case UP -> vertical(-1, shift);
                case DOWN -> vertical(1, shift);
                case HOME -> lineEdge(false, shift);
                case END -> lineEdge(true, shift);
                default -> handled = false;
            }
        }
        if (handled) {
            e.consume();
        }
    }

    private void selectAll() {
        anchorPara = 0;
        anchorOff = 0;
        caretPara = paras.size() - 1;
        caretOff = paras.get(caretPara).text.length();
        render();
    }

    /** Types text at the caret (used by automated UI checks). */
    public void type(String s) {
        insert(s);
    }

    /** A menu shortcut forwarded by the window (macOS menu bar): true if handled. */
    public boolean shortcut(KeyCode c) {
        if (c == KeyCode.Z && undo.isEmpty()) {
            // nothing typed to undo: finish editing and let the document undo its last change
            onDone.run();
            return false;
        }
        KeyEvent e = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", c, false, false, false, true);
        KeyEvent ctrl = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", c, false, true, false, false);
        keyPressed(e.isShortcutDown() ? e : ctrl);
        return c == KeyCode.A || c == KeyCode.C || c == KeyCode.X || c == KeyCode.V || c == KeyCode.B
                || c == KeyCode.I || c == KeyCode.U || c == KeyCode.Z || c == KeyCode.Y;
    }

    private TextStyle styleBeforeCaretOrSelection() {
        if (hasSelection()) {
            int[] r = range();
            return paras.get(r[0]).styleAt(r[1]);
        }
        return typing != null ? typing : styleBeforeCaret();
    }

    private void keyTyped(KeyEvent e) {
        String ch = e.getCharacter();
        // AltGr on Windows reports Ctrl+Alt: those characters (@, €, { ...) are typed text
        boolean altGr = e.isControlDown() && e.isAltDown();
        if ((e.isShortcutDown() && !altGr) || (e.isControlDown() && !altGr) || e.isMetaDown() || ch.isEmpty()
                || ch.charAt(0) < 0x20 || ch.charAt(0) == 0x7f) {
            return;
        }
        insert(ch);
        e.consume();
    }

    private void move(int d, boolean extend) {
        if (!extend && hasSelection()) {
            int[] r = range();
            caretPara = d < 0 ? r[0] : r[2];
            caretOff = d < 0 ? r[1] : r[3];
        } else if (d < 0) {
            if (caretOff > 0) {
                caretOff--;
                if (caretOff > 0 && Character.isLowSurrogate(paras.get(caretPara).text.charAt(caretOff))) {
                    caretOff--;
                }
            } else if (caretPara > 0) {
                caretPara--;
                caretOff = paras.get(caretPara).text.length();
            }
        } else {
            StringBuilder t = paras.get(caretPara).text;
            if (caretOff < t.length()) {
                caretOff += Character.isHighSurrogate(t.charAt(caretOff)) && caretOff + 1 < t.length() ? 2 : 1;
            } else if (caretPara < paras.size() - 1) {
                caretPara++;
                caretOff = 0;
            }
        }
        afterMove(extend);
    }

    private void wordJump(int d, boolean extend) {
        String t = paras.get(caretPara).text.toString();
        int o = caretOff;
        if (d < 0) {
            if (o == 0 && caretPara > 0) {
                caretPara--;
                caretOff = paras.get(caretPara).text.length();
                afterMove(extend);
                return;
            }
            while (o > 0 && !Character.isLetterOrDigit(t.charAt(o - 1))) {
                o--;
            }
            while (o > 0 && Character.isLetterOrDigit(t.charAt(o - 1))) {
                o--;
            }
        } else {
            if (o == t.length() && caretPara < paras.size() - 1) {
                caretPara++;
                caretOff = 0;
                afterMove(extend);
                return;
            }
            while (o < t.length() && Character.isLetterOrDigit(t.charAt(o))) {
                o++;
            }
            while (o < t.length() && !Character.isLetterOrDigit(t.charAt(o))) {
                o++;
            }
        }
        caretOff = o;
        afterMove(extend);
    }

    private void afterMove(boolean extend) {
        if (!extend) {
            anchorPara = caretPara;
            anchorOff = caretOff;
        }
        typing = null;
        lastEdit = "";
        render();
    }

    /** Up / down: the same x on the line above or below. */
    private void vertical(int d, boolean extend) {
        int li = lineOf(caretPara, caretOff);
        int target = li + d;
        if (target < 0) {
            caretPara = 0;
            caretOff = 0;
        } else if (target >= result.lines().size()) {
            caretPara = paras.size() - 1;
            caretOff = paras.get(caretPara).text.length();
        } else {
            double x = xAt(result.lines().get(li), caretOff);
            TextLayout.Line l = result.lines().get(target);
            caretPara = l.paragraph();
            caretOff = nearest(l, x);
        }
        afterMove(extend);
    }

    private void lineEdge(boolean end, boolean extend) {
        TextLayout.Line l = result.lines().get(lineOf(caretPara, caretOff));
        caretPara = l.paragraph();
        if (end) {
            int e = l.end();
            String t = paras.get(caretPara).text.toString();
            // before the spaces that end a wrapped line
            while (!l.last() && e > l.start() && e <= t.length() && t.charAt(e - 1) == ' ') {
                e--;
            }
            caretOff = e;
        } else {
            caretOff = l.start();
        }
        afterMove(extend);
    }

    // ------------------------------------------------------------------ mouse

    private void mousePressed(MouseEvent e) {
        requestFocus();
        int[] h = hit(e.getX(), e.getY());
        if (h != null) {
            caretPara = h[0];
            caretOff = h[1];
            if (e.getClickCount() == 2) {
                selectWord();
            } else if (e.getClickCount() >= 3) {
                anchorPara = caretPara;
                anchorOff = 0;
                caretOff = paras.get(caretPara).text.length();
                typing = null;
                render();
            } else {
                afterMove(e.isShiftDown());
            }
        }
        e.consume();
    }

    private void mouseDragged(MouseEvent e) {
        int[] h = hit(e.getX(), e.getY());
        if (h != null) {
            caretPara = h[0];
            caretOff = h[1];
            typing = null;
            render();
        }
        e.consume();
    }

    private void selectWord() {
        int[] w = wordAt(caretPara, caretOff);
        anchorPara = caretPara;
        anchorOff = w[0];
        caretOff = w[1];
        typing = null;
        render();
    }

    // ------------------------------------------------------------------ geometry (block points)

    /** The laid-out line that holds a caret position. */
    private int lineOf(int para, int off) {
        int found = -1;
        List<TextLayout.Line> lines = result.lines();
        for (int i = 0; i < lines.size(); i++) {
            TextLayout.Line l = lines.get(i);
            if (l.paragraph() != para) {
                continue;
            }
            found = i;
            if (off >= l.start() && (off < l.end() || l.last())) {
                return i;
            }
        }
        return Math.max(0, found);
    }

    /** x of a caret position on a line (block points). */
    private double xAt(TextLayout.Line l, int off) {
        TextLayout.Word after = null;
        TextLayout.Word before = null;
        for (TextLayout.Word w : l.words()) {
            int end = w.start() + w.text().length();
            if (off >= w.start() && off <= end) {
                return w.offsets()[off - w.start()];
            }
            if (w.start() > off && after == null) {
                after = w;
            }
            if (end < off) {
                before = w;
            }
        }
        if (after != null) {
            return after.x();
        }
        if (before != null) {
            // after the last word: trailing spaces
            Para p = paras.get(l.paragraph());
            int end = before.start() + before.text().length();
            String gap = p.text.substring(Math.min(end, p.text.length()), Math.min(off, p.text.length()))
                    .replace('\t', ' ');
            TextStyle st = p.styleAt(Math.max(0, off - 1));
            return before.x() + before.width() + faces.face(st).width(gap, st.size());
        }
        return l.x();
    }

    /** The caret position on a line nearest to x (block points). */
    private int nearest(TextLayout.Line l, double x) {
        int best = l.start();
        double bestD = Double.MAX_VALUE;
        int end = l.last() ? l.end() : Math.max(l.start(), l.end() - 1);
        String t = paras.get(l.paragraph()).text.toString();
        if (!l.last() && l.end() > l.start() && l.end() <= t.length() && t.charAt(l.end() - 1) != ' ') {
            end = l.end(); // a word broken across lines: the line's end is a valid position
        }
        for (int o = l.start(); o <= end; o++) {
            if (o > 0 && o < t.length() && Character.isLowSurrogate(t.charAt(o))) {
                continue;
            }
            double d = Math.abs(xAt(l, o) - x);
            if (d < bestD) {
                bestD = d;
                best = o;
            }
        }
        return best;
    }

    /** (paragraph, offset) at a point in editor coordinates (px), or null. */
    private int[] hit(double x, double y) {
        List<TextLayout.Line> lines = result.lines();
        if (lines.isEmpty()) {
            return new int[] {0, 0};
        }
        double py = y / scale;
        TextLayout.Line target = lines.get(lines.size() - 1);
        for (TextLayout.Line l : lines) {
            if (py < l.top() + l.height()) {
                target = l;
                break;
            }
        }
        return new int[] {target.paragraph(), nearest(target, x / scale)};
    }

    /** Caret x, top and bottom (px). */
    private double[] caretPoint() {
        if (result.lines().isEmpty()) {
            return new double[] {0, 0, 12 * scale};
        }
        TextLayout.Line l = result.lines().get(lineOf(caretPara, caretOff));
        double x = xAt(l, caretOff);
        double size = l.size();
        return new double[] {x * scale, (l.baseline() - size * 0.9) * scale, (l.baseline() + size * 0.25) * scale};
    }

    // ------------------------------------------------------------------ rendering

    private List<Paragraph> paragraphs() {
        List<Paragraph> ps = new ArrayList<>();
        for (int i = 0; i < paras.size(); i++) {
            Para p = paras.get(i);
            Paragraph q = p.toParagraph();
            if (p.text.isEmpty() && i == caretPara && typing != null) {
                q = q.withStyle(typing); // an empty paragraph shows the typing style's line height
            }
            ps.add(q);
        }
        return ps;
    }

    private static Font font(Face face, TextStyle s, double scale) {
        String family = face == null ? s.family() : face.displayFamily();
        return Font.font(family, s.bold() ? FontWeight.BOLD : FontWeight.NORMAL,
                s.italic() ? FontPosture.ITALIC : FontPosture.REGULAR, Math.max(1, s.size() * scale));
    }

    private void render() {
        result = TextLayout.layout(paragraphs(), block.width(), faces);
        content.getChildren().clear();
        for (TextLayout.Line l : result.lines()) {
            if (l.marker() != null) {
                Paragraph p = paras.get(l.paragraph()).template;
                content.getChildren().add(word(l.marker(), l.markerX(), l.baseline(), p.style(), l.markerFace(), -1));
            }
            for (TextLayout.Word w : l.words()) {
                content.getChildren().add(word(w.text(), w.x(), l.baseline(), w.style(), w.face(), w.width()));
                TextStyle st = w.style();
                if ((st.underline() || st.strike()) && !w.text().isBlank()) {
                    double y = st.underline() ? l.baseline() + st.size() * 0.12 : l.baseline() - st.size() * 0.28;
                    Line rule = new Line(w.x() * scale, (y - st.rise()) * scale, (w.x() + w.width()) * scale,
                            (y - st.rise()) * scale);
                    rule.setStroke(color(st));
                    rule.setStrokeWidth(Math.max(0.8, st.size() * 0.06 * scale));
                    content.getChildren().add(rule);
                }
            }
        }
        background.getChildren().clear();
        double h = Math.max(result.height(), 1) * scale;
        Rectangle own = new Rectangle(0, 0, block.width() * scale, h);
        own.setFill(Color.WHITE);
        background.getChildren().add(own);
        for (double[] m : masks) {
            Rectangle r = new Rectangle(m[0], m[1], m[2], m[3]);
            r.setFill(Color.WHITE);
            background.getChildren().add(r);
        }
        requestLayout();
        drawCaretAndSelection();
        fireCaretStyle();
    }

    /** A piece of text drawn at its laid-out place, stretched to the width the PDF font gives it. */
    private Node word(String s, double x, double baseline, TextStyle st, Face face, double width) {
        Text t = new Text(s.replace('\t', ' '));
        t.setFont(font(face, st, scale));
        t.setFill(color(st));
        t.setBoundsType(TextBoundsType.LOGICAL);
        t.setTextOrigin(javafx.geometry.VPos.BASELINE);
        t.setLayoutX(x * scale);
        t.setLayoutY((baseline - st.rise()) * scale);
        if (width > 0) {
            double fx = t.getLayoutBounds().getWidth();
            if (fx > 0.5) {
                double sx = width * scale / fx;
                if (sx > 0.5 && sx < 2) {
                    t.getTransforms().add(new Scale(sx, 1, 0, 0));
                }
            }
        }
        if (st.italic() && face != null && !face.italic()) {
            t.getTransforms().add(new javafx.scene.transform.Shear(-0.2, 0, 0, 0));
        }
        return t;
    }

    private static Color color(TextStyle s) {
        return Color.color(clamp(s.rgb()[0]), clamp(s.rgb()[1]), clamp(s.rgb()[2]));
    }

    private static double clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    private void drawCaretAndSelection() {
        overlay.getChildren().clear();
        if (hasSelection()) {
            int[] r = range();
            for (TextLayout.Line l : result.lines()) {
                int pi = l.paragraph();
                if (pi < r[0] || pi > r[2]) {
                    continue;
                }
                int a = pi == r[0] ? r[1] : 0;
                int b = pi == r[2] ? r[3] : paras.get(pi).text.length();
                int la = Math.max(a, l.start());
                int lb = Math.min(b, l.end());
                boolean toEnd = b > l.end() || (pi < r[2] && l.last());
                if (lb < la || (lb == la && !toEnd)) {
                    continue;
                }
                double x1 = xAt(l, la);
                double x2 = toEnd ? Math.max(xAt(l, lb), l.x() + l.width() + 2) : xAt(l, lb);
                Rectangle sel = new Rectangle(x1 * scale, l.top() * scale, Math.max(1, (x2 - x1) * scale),
                        l.height() * scale);
                sel.getStyleClass().add("rich-selection");
                overlay.getChildren().add(sel);
            }
        }
        double[] c = caretPoint();
        caret.setStartX(c[0]);
        caret.setEndX(c[0]);
        caret.setStartY(c[1]);
        caret.setEndY(c[2]);
        caret.setVisible(true);
        overlay.getChildren().add(caret);
        if (isFocused()) {
            blink.playFromStart();
        }
    }

    @Override
    protected void layoutChildren() {
        double w = block.width() * scale;
        double h = computePrefHeight(w);
        background.resizeRelocate(0, 0, w, h);
        content.resizeRelocate(0, 0, w, h);
        overlay.resizeRelocate(0, 0, w, h);
    }

    @Override
    protected double computePrefWidth(double h) {
        return block.width() * scale;
    }

    @Override
    protected double computePrefHeight(double w) {
        double min = paras.get(0).styleAt(0).size() * 1.2;
        return Math.max(result.height(), min) * scale;
    }

    void dispose() {
        blink.stop();
    }
}
