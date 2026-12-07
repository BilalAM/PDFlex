package io.github.pdfx.app.dialogs;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.viewer.PageLayout;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.meta.DocumentService;
import io.github.pdfx.core.security.SecurityService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** Small modal dialogs. All methods must be called on the FX thread. */
public final class Dialogs {

    private Dialogs() {
    }

    private static <T> Dialog<T> dialog(String title, String header) {
        Dialog<T> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(title);
        d.setHeaderText(header);
        d.setResizable(true);
        return d;
    }

    private static GridPane grid() {
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        g.setPadding(new Insets(10, 4, 4, 4));
        ColumnConstraints c0 = new ColumnConstraints();
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        c1.setMinWidth(260);
        g.getColumnConstraints().addAll(c0, c1);
        return g;
    }

    private static void focusLater(Node n) {
        Platform.runLater(n::requestFocus);
    }

    public static Optional<String> prompt(String title, String header, String initial, boolean multiline) {
        Dialog<String> d = dialog(title, header);
        TextInputControl input;
        if (multiline) {
            TextArea ta = new TextArea(initial);
            ta.setWrapText(true);
            ta.setPrefRowCount(6);
            ta.setPrefColumnCount(40);
            input = ta;
        } else {
            input = new TextField(initial);
            ((TextField) input).setPrefColumnCount(30);
        }
        d.getDialogPane().setContent(input);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b == ButtonType.OK ? input.getText() : null);
        focusLater(input);
        return d.showAndWait();
    }

    public static Optional<String> password(String fileName, boolean retry) {
        Dialog<String> d = dialog(I18n.t("dialog.password.title"),
                retry ? I18n.t("dialog.password.wrong", fileName) : I18n.t("dialog.password.header", fileName));
        PasswordField pf = new PasswordField();
        pf.setPromptText(I18n.t("dialog.password.prompt"));
        d.getDialogPane().setContent(pf);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b == ButtonType.OK ? pf.getText() : null);
        focusLater(pf);
        return d.showAndWait();
    }

    /** Returns a 0-based page index. */
    public static Optional<Integer> goToPage(int current, int count) {
        Dialog<Integer> d = dialog(I18n.t("dialog.goto.title"), I18n.t("dialog.goto.header", count));
        Spinner<Integer> sp = new Spinner<>(1, count, current + 1);
        sp.setEditable(true);
        d.getDialogPane().setContent(sp);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> {
            if (b != ButtonType.OK) {
                return null;
            }
            try {
                sp.increment(0); // commit typed text
                return Math.max(1, Math.min(count, Integer.parseInt(sp.getEditor().getText().strip()))) - 1;
            } catch (NumberFormatException e) {
                return sp.getValue() - 1;
            }
        });
        focusLater(sp.getEditor());
        return d.showAndWait();
    }

    /** Shows all document metadata; returns edited title/author/subject/keywords if changed. */
    public static Optional<DocumentService.Metadata> properties(DocumentService.Properties props,
            io.github.pdfx.core.meta.MetadataService.Report report, boolean editable) {
        Dialog<DocumentService.Metadata> d = dialog(I18n.t("dialog.properties.title"), null);
        var sections = report.sections();

        // Description: editable fields + document information
        GridPane g = propertyGrid();
        TextField title = new TextField(props.metadata().title());
        TextField author = new TextField(props.metadata().author());
        TextField subject = new TextField(props.metadata().subject());
        TextArea keywords = new TextArea(props.metadata().keywords());
        keywords.setPrefRowCount(2);
        keywords.setWrapText(true);
        for (TextInputControl f : List.of(title, author, subject, keywords)) {
            f.setEditable(editable);
        }
        int r = 0;
        g.addRow(r++, new Label(I18n.t("prop.title")), title);
        g.addRow(r++, new Label(I18n.t("prop.author")), author);
        g.addRow(r++, new Label(I18n.t("prop.subject")), subject);
        g.addRow(r++, new Label(I18n.t("prop.keywords")), keywords);
        var info = sections.getOrDefault("Document information", Map.of());
        for (Map.Entry<String, String> e : info.entrySet()) {
            if (List.of("Title", "Author", "Subject", "Keywords").contains(e.getKey())) {
                continue;
            }
            g.addRow(r++, new Label(e.getKey()), value(e.getValue()));
        }
        var file = sections.getOrDefault("File & format", Map.of());
        for (String k : List.of("File name", "Location", "File size", "PDF version")) {
            if (file.containsKey(k)) {
                g.addRow(r++, new Label(k), value(file.get(k)));
            }
        }

        TabPane tabs = new TabPane();
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.description"), scroll(g)));
        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.advanced"), scroll(sectionGrid(sections,
                List.of("File & format", "Pages", "Viewing", "Structure")))));
        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.content"), scroll(sectionGrid(sections,
                List.of("Content")))));

        javafx.scene.control.TableView<io.github.pdfx.core.meta.MetadataService.FontRow> fonts =
                new javafx.scene.control.TableView<>(FXCollections.observableArrayList(report.fonts()));
        addColumn(fonts, I18n.t("prop.font.name"), 230, io.github.pdfx.core.meta.MetadataService.FontRow::name);
        addColumn(fonts, I18n.t("prop.font.type"), 150, io.github.pdfx.core.meta.MetadataService.FontRow::type);
        addColumn(fonts, I18n.t("prop.font.encoding"), 130, io.github.pdfx.core.meta.MetadataService.FontRow::encoding);
        addColumn(fonts, I18n.t("prop.font.embedded"), 110, f -> f.embedded() ? (f.subset()
                ? I18n.t("prop.font.subset") : I18n.t("prop.yes")) : I18n.t("prop.no"));
        addColumn(fonts, I18n.t("prop.font.pages"), 90, io.github.pdfx.core.meta.MetadataService.FontRow::pages);
        fonts.setPlaceholder(new Label(I18n.t("prop.none")));
        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.fonts") + " (" + report.fonts().size() + ")", fonts));

        javafx.scene.control.TableView<io.github.pdfx.core.meta.MetadataService.ImageRow> images =
                new javafx.scene.control.TableView<>(FXCollections.observableArrayList(report.images()));
        addColumn(images, I18n.t("prop.img.page"), 55, i -> String.valueOf(i.page()));
        addColumn(images, I18n.t("prop.img.name"), 80, io.github.pdfx.core.meta.MetadataService.ImageRow::name);
        addColumn(images, I18n.t("prop.img.size"), 110, i -> i.width() + " × " + i.height());
        addColumn(images, I18n.t("prop.img.colors"), 140, io.github.pdfx.core.meta.MetadataService.ImageRow::colorSpace);
        addColumn(images, I18n.t("prop.img.bits"), 60, i -> String.valueOf(i.bitsPerComponent()));
        addColumn(images, I18n.t("prop.img.filter"), 130, io.github.pdfx.core.meta.MetadataService.ImageRow::filter);
        addColumn(images, I18n.t("prop.img.bytes"), 90, i -> DocumentService.humanSize(i.bytes()));
        images.setPlaceholder(new Label(I18n.t("prop.none")));
        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.images") + " (" + report.images().size() + ")", images));

        tabs.getTabs().add(new Tab(I18n.t("dialog.properties.security"), scroll(sectionGrid(sections,
                List.of("Security")))));

        GridPane xmpGrid = propertyGrid();
        int xr = 0;
        for (Map.Entry<String, String> e : report.xmp().entrySet()) {
            xmpGrid.addRow(xr++, new Label(e.getKey()), value(e.getValue()));
        }
        if (xr == 0) {
            xmpGrid.addRow(0, new Label(I18n.t("prop.noXmp")));
        }
        TextArea raw = new TextArea(report.xmpRaw());
        raw.setEditable(false);
        raw.setStyle("-fx-font-family: 'monospaced'; -fx-font-size: 11px;");
        raw.setPrefRowCount(12);
        VBox xmpBox = new VBox(10, xmpGrid, new Label(I18n.t("prop.rawXmp")), raw);
        xmpBox.setPadding(new Insets(4));
        tabs.getTabs().add(new Tab("XMP", scroll(xmpBox)));
        tabs.setPrefSize(820, 580);
        d.setResizable(true);
        d.getDialogPane().setMinSize(640, 480);
        d.getDialogPane().setPrefSize(880, 680);
        d.setOnShown(e -> Platform.runLater(() -> {
            javafx.stage.Window w = d.getDialogPane().getScene().getWindow();
            if (w.getWidth() < 860) {
                w.setWidth(880);
                w.setHeight(700);
                if (Fx.owner() != null) {
                    w.setX(Fx.owner().getX() + (Fx.owner().getWidth() - 880) / 2);
                    w.setY(Fx.owner().getY() + Math.max(40, (Fx.owner().getHeight() - 700) / 2));
                }
            }
        }));

        ButtonType copy = new ButtonType(I18n.t("prop.copyAll"), javafx.scene.control.ButtonBar.ButtonData.LEFT);
        d.getDialogPane().setContent(tabs);
        d.getDialogPane().getButtonTypes().addAll(copy, ButtonType.OK, ButtonType.CANCEL);
        Node copyButton = d.getDialogPane().lookupButton(copy);
        copyButton.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume(); // keep the dialog open
            StringBuilder sb = new StringBuilder();
            sections.forEach((name, rows) -> {
                sb.append("== ").append(name).append(" ==\n");
                rows.forEach((k, v) -> sb.append(k.strip()).append(": ").append(v).append('\n'));
                sb.append('\n');
            });
            sb.append("== Fonts ==\n");
            report.fonts().forEach(f -> sb.append(f.name()).append(" | ").append(f.type()).append(" | ")
                    .append(f.encoding()).append(" | embedded=").append(f.embedded()).append(" | pages ")
                    .append(f.pages()).append('\n'));
            sb.append("\n== XMP ==\n");
            report.xmp().forEach((k, v) -> sb.append(k).append(": ").append(v).append('\n'));
            javafx.scene.input.ClipboardContent cc = new javafx.scene.input.ClipboardContent();
            cc.putString(sb.toString());
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(cc);
        });
        d.setResultConverter(b -> {
            if (b != ButtonType.OK || !editable) {
                return null;
            }
            DocumentService.Metadata m = new DocumentService.Metadata(title.getText(), author.getText(),
                    subject.getText(), keywords.getText());
            return m.equals(props.metadata()) ? null : m;
        });
        return d.showAndWait();
    }

    private static GridPane propertyGrid() {
        GridPane g = grid();
        g.getColumnConstraints().get(0).setMinWidth(210);
        return g;
    }

    private static Node value(String v) {
        TextField f = new TextField(v == null ? "" : v);
        f.setEditable(false);
        f.getStyleClass().add("prop-value");
        if (v != null && v.contains("\n")) {
            TextArea a = new TextArea(v);
            a.setEditable(false);
            a.setPrefRowCount(Math.min(6, v.split("\n").length));
            a.getStyleClass().add("prop-value");
            return a;
        }
        return f;
    }

    private static Node scroll(Node content) {
        javafx.scene.control.ScrollPane sp = new javafx.scene.control.ScrollPane(content);
        sp.setFitToWidth(true);
        return sp;
    }

    private static GridPane sectionGrid(Map<String, Map<String, String>> sections, List<String> names) {
        GridPane g = propertyGrid();
        int r = 0;
        for (String name : names) {
            Map<String, String> rows = sections.get(name);
            if (rows == null) {
                continue;
            }
            Label h = new Label(name);
            h.getStyleClass().add("prop-section");
            g.add(h, 0, r++, 2, 1);
            for (Map.Entry<String, String> e : rows.entrySet()) {
                Label k = new Label(e.getKey());
                if (e.getKey().startsWith("   ")) {
                    k.setPadding(new Insets(0, 0, 0, 16));
                    k.setText(e.getKey().strip());
                }
                g.addRow(r++, k, value(e.getValue()));
            }
        }
        return g;
    }

    private static <T> void addColumn(javafx.scene.control.TableView<T> table, String title, double width,
                                      java.util.function.Function<T, String> getter) {
        javafx.scene.control.TableColumn<T, String> c = new javafx.scene.control.TableColumn<>(title);
        c.setCellValueFactory(cd -> new javafx.beans.property.SimpleStringProperty(getter.apply(cd.getValue())));
        c.setPrefWidth(width);
        table.getColumns().add(c);
    }

    public static Optional<SecurityService.Protection> protect() {
        Dialog<SecurityService.Protection> d = dialog(I18n.t("dialog.protect.title"), I18n.t("dialog.protect.header"));
        GridPane g = grid();
        // the simple case first (as most people want it): a password to open the file
        CheckBox requireOpen = new CheckBox(I18n.t("dialog.protect.requireOpen"));
        requireOpen.setSelected(true);
        PasswordField user = new PasswordField();
        PasswordField user2 = new PasswordField();
        TextField userShown = new TextField();
        CheckBox show = new CheckBox(I18n.t("dialog.protect.show"));
        userShown.textProperty().bindBidirectional(user.textProperty());
        userShown.visibleProperty().bind(show.selectedProperty());
        userShown.managedProperty().bind(show.selectedProperty());
        user.visibleProperty().bind(show.selectedProperty().not());
        user.managedProperty().bind(show.selectedProperty().not());
        user2.disableProperty().bind(requireOpen.selectedProperty().not().or(show.selectedProperty()));
        user.disableProperty().bind(requireOpen.selectedProperty().not());
        userShown.disableProperty().bind(requireOpen.selectedProperty().not());
        // optional: limits on printing, copying, changing, with their own password
        CheckBox restrict = new CheckBox(I18n.t("dialog.protect.restrict"));
        PasswordField owner = new PasswordField();
        PasswordField owner2 = new PasswordField();
        CheckBox print = new CheckBox(I18n.t("perm.print"));
        CheckBox copy = new CheckBox(I18n.t("perm.copy"));
        CheckBox modify = new CheckBox(I18n.t("perm.modify"));
        CheckBox annotate = new CheckBox(I18n.t("perm.annotate"));
        CheckBox fill = new CheckBox(I18n.t("perm.fill"));
        CheckBox assemble = new CheckBox(I18n.t("perm.assemble"));
        for (CheckBox c : List.of(print, copy, annotate, fill)) {
            c.setSelected(true);
        }
        VBox perms = new VBox(6, print, copy, modify, annotate, fill, assemble);
        GridPane limits = grid();
        limits.addRow(0, new Label(I18n.t("dialog.protect.ownerPassword")), owner);
        limits.addRow(1, new Label(I18n.t("dialog.protect.confirm")), owner2);
        limits.addRow(2, new Label(I18n.t("dialog.protect.allow")), perms);
        limits.setPadding(new Insets(0, 0, 0, 24));
        limits.visibleProperty().bind(restrict.selectedProperty());
        limits.managedProperty().bind(restrict.selectedProperty());
        Label error = new Label();
        error.getStyleClass().add("danger");
        int r = 0;
        g.add(requireOpen, 0, r++, 2, 1);
        g.addRow(r++, new Label(I18n.t("dialog.protect.userPassword")), new javafx.scene.layout.StackPane(user,
                userShown));
        g.addRow(r++, new Label(I18n.t("dialog.protect.confirm")), user2);
        g.add(show, 1, r++);
        g.add(restrict, 0, r++, 2, 1);
        g.add(limits, 0, r++, 2, 1);
        g.add(error, 0, r, 2, 1);
        d.getDialogPane().setContent(g);
        ButtonType protectButton = new ButtonType(I18n.t("dialog.protect.ok"), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        d.getDialogPane().getButtonTypes().addAll(protectButton, ButtonType.CANCEL);
        Node ok = d.getDialogPane().lookupButton(protectButton);
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            String msg = null;
            boolean open = requireOpen.isSelected();
            if (!open && !restrict.isSelected()) {
                msg = I18n.t("dialog.protect.nothing");
            } else if (open && (user.getText().isEmpty()
                    || (!show.isSelected() && !user.getText().equals(user2.getText())))) {
                msg = I18n.t("dialog.protect.userMismatch");
            } else if (restrict.isSelected() && owner.getText().isEmpty()) {
                msg = I18n.t("dialog.protect.ownerRequired");
            } else if (restrict.isSelected() && !owner.getText().equals(owner2.getText())) {
                msg = I18n.t("dialog.protect.mismatch");
            } else if (restrict.isSelected() && open && user.getText().equals(owner.getText())) {
                msg = I18n.t("dialog.protect.samePassword");
            }
            if (msg != null) {
                error.setText(msg);
                e.consume();
            }
        });
        d.setResultConverter(b -> {
            if (b != protectButton) {
                return null;
            }
            if (!restrict.isSelected()) {
                // only an open password: whoever knows it may do everything (and remove it again)
                return new SecurityService.Protection(user.getText(), user.getText(), true, true, true, true, true,
                        true);
            }
            return new SecurityService.Protection(requireOpen.isSelected() ? user.getText() : "", owner.getText(),
                    print.isSelected(), copy.isSelected(), modify.isSelected(), annotate.isSelected(),
                    fill.isSelected(), assemble.isSelected());
        });
        return d.showAndWait();
    }

    /** Where a link goes: web address or page. {@code page} is 0-based (-1 = none). */
    public static Optional<io.github.pdfx.core.nav.LinkService.Target> link(String uri, int page, int pageCount) {
        Dialog<io.github.pdfx.core.nav.LinkService.Target> d = dialog(I18n.t("dialog.link.title"),
                I18n.t("dialog.link.header"));
        GridPane g = grid();
        javafx.scene.control.ToggleGroup kind = new javafx.scene.control.ToggleGroup();
        javafx.scene.control.RadioButton web = new javafx.scene.control.RadioButton(I18n.t("dialog.link.web"));
        javafx.scene.control.RadioButton toPage = new javafx.scene.control.RadioButton(I18n.t("dialog.link.page"));
        web.setToggleGroup(kind);
        toPage.setToggleGroup(kind);
        TextField address = new TextField(uri == null ? "https://" : uri);
        Spinner<Integer> number = new Spinner<>(1, Math.max(1, pageCount), Math.max(1, page + 1));
        number.setEditable(true);
        if (page >= 0 && uri == null) {
            toPage.setSelected(true);
        } else {
            web.setSelected(true);
        }
        address.disableProperty().bind(web.selectedProperty().not());
        number.disableProperty().bind(toPage.selectedProperty().not());
        g.addRow(0, web, address);
        g.addRow(1, toPage, number);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b != ButtonType.OK ? null : web.isSelected()
                ? io.github.pdfx.core.nav.LinkService.Target.web(address.getText())
                : io.github.pdfx.core.nav.LinkService.Target.page(number.getValue() - 1));
        return d.showAndWait().filter(t -> t.uri() == null || (!t.uri().isBlank() && !t.uri().equals("https://")));
    }

    public record TextBox(String text, float size, float[] color) {
    }

    /** Edits a text box comment: its text, font size and colour. */
    public static Optional<TextBox> textBox(String text, float size, float[] color) {
        Dialog<TextBox> d = dialog(I18n.t("dialog.textBox.title"), I18n.t("dialog.textBox.header"));
        GridPane g = grid();
        javafx.scene.control.TextArea area = new javafx.scene.control.TextArea(text);
        area.setPrefRowCount(5);
        area.setWrapText(true);
        Spinner<Double> sz = new Spinner<>(4, 96, size > 0 ? size : 12, 1);
        sz.setEditable(true);
        javafx.scene.control.ColorPicker col = new javafx.scene.control.ColorPicker(color == null
                ? javafx.scene.paint.Color.BLACK : javafx.scene.paint.Color.color(color[0], color[1], color[2]));
        g.addRow(0, new Label(I18n.t("dialog.textBox.text")), area);
        g.addRow(1, new Label(I18n.t("dialog.textBox.size")), sz);
        g.addRow(2, new Label(I18n.t("dialog.textBox.color")), col);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b != ButtonType.OK ? null : new TextBox(area.getText(), sz.getValue().floatValue(),
                io.github.pdfx.app.tools.EditStyle.rgb(col.getValue())));
        return d.showAndWait();
    }

    public record NewDocument(int pages, io.github.pdfx.core.content.CreateService.Size size, boolean landscape) {
    }

    /** File > Create > Blank PDF: page size, orientation and number of pages. */
    public static Optional<NewDocument> newDocument() {
        Dialog<NewDocument> d = dialog(I18n.t("dialog.new.title"), I18n.t("dialog.new.header"));
        GridPane g = grid();
        ComboBox<io.github.pdfx.core.content.CreateService.Size> size = new ComboBox<>(
                javafx.collections.FXCollections.observableArrayList(io.github.pdfx.core.content.CreateService.Size.values()));
        size.setValue(io.github.pdfx.core.content.CreateService.defaultSize()); // by the region setting
        size.setConverter(new EnumConverter<>("pageSize."));
        javafx.scene.control.ToggleGroup orientation = new javafx.scene.control.ToggleGroup();
        javafx.scene.control.RadioButton portrait = new javafx.scene.control.RadioButton(I18n.t("dialog.new.portrait"));
        javafx.scene.control.RadioButton landscape = new javafx.scene.control.RadioButton(I18n.t("dialog.new.landscape"));
        portrait.setToggleGroup(orientation);
        landscape.setToggleGroup(orientation);
        portrait.setSelected(true);
        Spinner<Integer> pages = new Spinner<>(1, 500, 1);
        pages.setEditable(true);
        g.addRow(0, new Label(I18n.t("dialog.new.size")), size);
        g.addRow(1, new Label(I18n.t("dialog.new.orientation")), new javafx.scene.layout.HBox(12, portrait, landscape));
        g.addRow(2, new Label(I18n.t("dialog.new.pages")), pages);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        ((javafx.scene.control.Button) d.getDialogPane().lookupButton(ButtonType.OK)).setText(I18n.t("dialog.new.create"));
        d.setResultConverter(b -> b == ButtonType.OK ? new NewDocument(pages.getValue(), size.getValue(),
                landscape.isSelected()) : null);
        return d.showAndWait();
    }

    public enum SplitMode { EVERY, AT_PAGES, BOOKMARKS }

    /** @param pages for AT_PAGES: 1-based pages that start a new file, e.g. "4, 10" */
    public record SplitRequest(SplitMode mode, int every, String pages) {
    }

    public static Optional<SplitRequest> split(int pageCount) {
        Dialog<SplitRequest> d = dialog(I18n.t("dialog.split.title"), I18n.t("dialog.split.header", pageCount));
        javafx.scene.control.ToggleGroup g = new javafx.scene.control.ToggleGroup();
        javafx.scene.control.RadioButton every = new javafx.scene.control.RadioButton(I18n.t("dialog.split.every"));
        javafx.scene.control.RadioButton at = new javafx.scene.control.RadioButton(I18n.t("dialog.split.at"));
        javafx.scene.control.RadioButton bm = new javafx.scene.control.RadioButton(I18n.t("dialog.split.bookmarks"));
        every.setToggleGroup(g);
        at.setToggleGroup(g);
        bm.setToggleGroup(g);
        every.setSelected(true);
        Spinner<Integer> sp = new Spinner<>(1, Math.max(1, pageCount), 1);
        sp.setEditable(true);
        TextField pages = new TextField();
        pages.setPromptText(I18n.t("dialog.split.atPrompt"));
        sp.disableProperty().bind(every.selectedProperty().not());
        pages.disableProperty().bind(at.selectedProperty().not());
        GridPane grid = grid();
        grid.addRow(0, every, sp);
        grid.addRow(1, at, pages);
        grid.add(bm, 0, 2, 2, 1);
        d.getDialogPane().setContent(grid);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> {
            if (b != ButtonType.OK) {
                return null;
            }
            SplitMode m = every.isSelected() ? SplitMode.EVERY : at.isSelected() ? SplitMode.AT_PAGES : SplitMode.BOOKMARKS;
            return new SplitRequest(m, sp.getValue(), pages.getText());
        });
        return d.showAndWait();
    }

    public static Optional<io.github.pdfx.core.clean.SanitizeService.Options> sanitize() {
        Dialog<io.github.pdfx.core.clean.SanitizeService.Options> d = dialog(I18n.t("menu.protect.sanitize"),
                I18n.t("dialog.sanitize.header"));
        CheckBox meta = new CheckBox(I18n.t("dialog.sanitize.metadata"));
        CheckBox js = new CheckBox(I18n.t("dialog.sanitize.javascript"));
        CheckBox att = new CheckBox(I18n.t("dialog.sanitize.attachments"));
        CheckBox comments = new CheckBox(I18n.t("dialog.sanitize.comments"));
        CheckBox bookmarks = new CheckBox(I18n.t("dialog.sanitize.bookmarks"));
        meta.setSelected(true);
        js.setSelected(true);
        att.setSelected(true);
        Label note = new Label(I18n.t("dialog.sanitize.note"));
        note.setWrapText(true);
        note.getStyleClass().add("text-muted");
        note.setMaxWidth(420);
        d.getDialogPane().setContent(new VBox(8, meta, js, att, comments, bookmarks, note));
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b != ButtonType.OK ? null : new io.github.pdfx.core.clean.SanitizeService.Options(
                meta.isSelected(), js.isSelected(), att.isSelected(), comments.isSelected(), bookmarks.isSelected()));
        return d.showAndWait();
    }

    /** Page range input, e.g. for extract / delete. Returns the raw text. */
    public static Optional<String> pageRange(String title, String header, String initial) {
        return prompt(title, header, initial, false);
    }

    public record PreferencesResult(String author, boolean dark, PdfViewport.ZoomMode zoom, PageLayout.Mode layout,
                                    boolean highlightFields, boolean restoreView, int cacheMb, boolean panelsLeft,
                                    boolean autosave, int textSize) {
    }

    public static Optional<PreferencesResult> preferences() {
        Dialog<PreferencesResult> d = dialog(I18n.t("dialog.prefs.title"), null);
        GridPane g = grid();
        TextField author = new TextField(AppPrefs.author());
        CheckBox dark = new CheckBox(I18n.t("dialog.prefs.dark"));
        dark.setSelected(AppPrefs.darkTheme());
        ComboBox<PdfViewport.ZoomMode> zoom = new ComboBox<>(FXCollections.observableArrayList(
                PdfViewport.ZoomMode.FIT_WIDTH, PdfViewport.ZoomMode.FIT_PAGE, PdfViewport.ZoomMode.ACTUAL_SIZE));
        zoom.setValue(parse(PdfViewport.ZoomMode.class, AppPrefs.defaultZoom(), PdfViewport.ZoomMode.FIT_WIDTH));
        zoom.setConverter(new EnumConverter<>("zoom."));
        ComboBox<PageLayout.Mode> layout = new ComboBox<>(FXCollections.observableArrayList(PageLayout.Mode.values()));
        layout.setValue(parse(PageLayout.Mode.class, AppPrefs.defaultLayout(), PageLayout.Mode.CONTINUOUS));
        layout.setConverter(new EnumConverter<>("layout."));
        CheckBox fields = new CheckBox(I18n.t("dialog.prefs.highlightFields"));
        fields.setSelected(AppPrefs.highlightFields());
        CheckBox restore = new CheckBox(I18n.t("dialog.prefs.restoreView"));
        restore.setSelected(AppPrefs.restoreViewState());
        CheckBox panelsLeft = new CheckBox(I18n.t("dialog.prefs.panelsLeft"));
        panelsLeft.setSelected(AppPrefs.panelsOnLeft());
        CheckBox autosave = new CheckBox(I18n.t("dialog.prefs.autosave"));
        autosave.setSelected(AppPrefs.autosave());
        // at most a quarter of the Java heap, so a large cache cannot run the app out of memory
        int maxCache = (int) Math.max(128, Math.min(4096, Runtime.getRuntime().maxMemory() / (4L * 1024 * 1024)));
        Spinner<Integer> cache = new Spinner<>(64, maxCache, Math.min(AppPrefs.cacheMegabytes(), maxCache), 64);
        cache.setEditable(true);
        ComboBox<String> textSize = new ComboBox<>(FXCollections.observableArrayList(I18n.t("textSize.normal"),
                I18n.t("textSize.large"), I18n.t("textSize.extraLarge")));
        textSize.getSelectionModel().select(AppPrefs.textSize());
        int r = 0;
        g.addRow(r++, new Label(I18n.t("dialog.prefs.author")), author);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.textSize")), textSize);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.theme")), dark);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.zoom")), zoom);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.layout")), layout);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.forms")), fields);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.view")), restore);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.panels")), panelsLeft);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.saving")), autosave);
        g.addRow(r++, new Label(I18n.t("dialog.prefs.cache")), cache);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b != ButtonType.OK ? null : new PreferencesResult(author.getText().strip(),
                dark.isSelected(), zoom.getValue(), layout.getValue(), fields.isSelected(), restore.isSelected(),
                cache.getValue(), panelsLeft.isSelected(), autosave.isSelected(),
                Math.max(0, textSize.getSelectionModel().getSelectedIndex())));
        return d.showAndWait();
    }

    public static <E extends Enum<E>> E parse(Class<E> type, String name, E fallback) {
        try {
            return Enum.valueOf(type, name);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** Displays enum constants via i18n keys {@code prefix + NAME}. */
    public static final class EnumConverter<E extends Enum<E>> extends javafx.util.StringConverter<E> {
        private final String prefix;

        public EnumConverter(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public String toString(E e) {
            return e == null ? "" : I18n.t(prefix + e.name());
        }

        @Override
        public E fromString(String s) {
            throw new UnsupportedOperationException();
        }
    }
}
