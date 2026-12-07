package io.github.pdfx.app.dialogs;

import io.github.pdfx.app.AppPrefs;
import io.github.pdfx.app.Fx;
import io.github.pdfx.app.I18n;
import io.github.pdfx.app.tools.EditStyle;
import io.github.pdfx.core.content.FontCatalog;
import io.github.pdfx.core.content.PageDesignService;
import io.github.pdfx.core.pages.PageService;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Slider;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

/**
 * Dialogs of the Page design tools (Edit panel): header and footer, page numbers, watermark,
 * background and crop, each with an "All pages / Pages" choice.
 */
public final class PageDesignDialogs {

    /** What to apply and to which pages (0-based). */
    public record Request<T>(T settings, List<Integer> pages) {
    }

    private PageDesignDialogs() {
    }

    // ------------------------------------------------------------------ helpers

    private static <T> Dialog<T> dialog(String titleKey, String headerKey) {
        Dialog<T> d = new Dialog<>();
        d.initOwner(Fx.owner());
        d.setTitle(I18n.t(titleKey));
        d.setHeaderText(I18n.t(headerKey));
        d.setResizable(true);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        ((Button) d.getDialogPane().lookupButton(ButtonType.OK)).setText(I18n.t("design.apply"));
        return d;
    }

    private static GridPane grid() {
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(8);
        g.setPadding(new Insets(10, 4, 4, 4));
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE); // labels are never cut off
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(Priority.ALWAYS);
        c1.setMinWidth(300);
        g.getColumnConstraints().addAll(c0, c1);
        return g;
    }

    private static Label label(String key) {
        return new Label(I18n.t(key));
    }

    private static ComboBox<String> fontBox(String initial) {
        ComboBox<String> c = new ComboBox<>();
        c.setEditable(true);
        c.setMaxWidth(Double.MAX_VALUE);
        c.setValue(initial);
        FontCatalog.load().thenAccept(m -> javafx.application.Platform.runLater(() ->
                c.setItems(FXCollections.observableArrayList(FontCatalog.familyNames()))));
        return c;
    }

    /** "All pages" or "Pages: [..]". */
    private static final class PageChoice {
        final RadioButton all = new RadioButton(I18n.t("design.allPages"));
        final RadioButton some = new RadioButton(I18n.t("design.pages"));
        final TextField range = new TextField();
        final HBox node;

        PageChoice(int current) {
            ToggleGroup g = new ToggleGroup();
            all.setToggleGroup(g);
            some.setToggleGroup(g);
            all.setSelected(true);
            range.setPromptText("1-3, 5");
            range.setText(String.valueOf(current + 1));
            range.disableProperty().bind(some.selectedProperty().not());
            node = new HBox(10, all, some, range);
            node.setAlignment(Pos.CENTER_LEFT);
        }

        List<Integer> pages(int count) {
            if (all.isSelected()) {
                List<Integer> l = new java.util.ArrayList<>();
                for (int i = 0; i < count; i++) {
                    l.add(i);
                }
                return l;
            }
            return PageService.parseRanges(range.getText(), count);
        }
    }

    private static <T> Optional<Request<T>> show(Dialog<Request<T>> d, Node content, Label error,
                                                 java.util.function.Supplier<Request<T>> result) {
        VBox box = new VBox(10, content, error);
        error.getStyleClass().add("danger");
        d.getDialogPane().setContent(box);
        Node ok = d.getDialogPane().lookupButton(ButtonType.OK);
        Request<T>[] holder = new Request[1];
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            try {
                holder[0] = result.get();
            } catch (IllegalArgumentException ex) {
                error.setText(ex.getMessage());
                e.consume();
            }
        });
        d.setResultConverter(b -> b == ButtonType.OK ? holder[0] : null);
        return d.showAndWait();
    }

    // ------------------------------------------------------------------ dialogs

    /** Header & footer with six text boxes (left, centre, right) and buttons to insert page number/date. */
    public static Optional<Request<PageDesignService.HeaderFooter>> headerFooter(int pageCount, int current,
                                                                                    boolean numbersOnly) {
        return headerFooter(pageCount, current, numbersOnly, null);
    }

    /** @param initial the pages' current header & footer (shown for changing it), or null */
    public static Optional<Request<PageDesignService.HeaderFooter>> headerFooter(int pageCount, int current,
            boolean numbersOnly, PageDesignService.HeaderFooter initial) {
        Dialog<Request<PageDesignService.HeaderFooter>> d = dialog(
                numbersOnly ? "design.numbers.title" : "design.hf.title",
                numbersOnly ? "design.numbers.header" : "design.hf.header");
        GridPane g = grid();
        TextField hl = new TextField();
        TextField hc = new TextField();
        TextField hr = new TextField();
        TextField fl = new TextField();
        TextField fc = new TextField(numbersOnly ? I18n.t("design.numbers.default") : "");
        TextField fr = new TextField();
        TextField[] all = {hl, hc, hr, fl, fc, fr};
        TextField[] focused = {fc};
        for (TextField t : all) {
            t.focusedProperty().addListener((o, a, b) -> {
                if (b) {
                    focused[0] = t;
                }
            });
        }
        int r = 0;
        if (!numbersOnly) {
            HBox header = new HBox(6, hl, hc, hr);
            HBox footer = new HBox(6, fl, fc, fr);
            for (TextField t : all) {
                HBox.setHgrow(t, Priority.ALWAYS);
            }
            hl.setPromptText(I18n.t("design.left"));
            hc.setPromptText(I18n.t("design.center"));
            hr.setPromptText(I18n.t("design.right"));
            fl.setPromptText(I18n.t("design.left"));
            fc.setPromptText(I18n.t("design.center"));
            fr.setPromptText(I18n.t("design.right"));
            g.addRow(r++, label("design.hf.headerRow"), header);
            g.addRow(r++, label("design.hf.footerRow"), footer);
            HBox insert = new HBox(6);
            for (String[] p : new String[][] {{"design.insertPage", "{page}"}, {"design.insertPages", "{pages}"},
                {"design.insertDate", "{date}"}}) {
                Button b = new Button(I18n.t(p[0]));
                b.setOnAction(e -> {
                    TextField t = focused[0];
                    t.insertText(t.getCaretPosition(), p[1]);
                    t.requestFocus();
                });
                insert.getChildren().add(b);
            }
            g.addRow(r++, new Label(), insert);
        } else {
            ComboBox<String> format = new ComboBox<>(FXCollections.observableArrayList(
                    I18n.t("design.numbers.default"), "{page}", "{page} / {pages}", "- {page} -", "{label}"));
            format.setEditable(true);
            format.setValue(fc.getText());
            format.valueProperty().addListener((o, a, b) -> fc.setText(b));
            format.getEditor().textProperty().addListener((o, a, b) -> fc.setText(b));
            ComboBox<String> where = new ComboBox<>(FXCollections.observableArrayList(I18n.t("design.where.bottomCenter"),
                    I18n.t("design.where.bottomRight"), I18n.t("design.where.topRight")));
            where.getSelectionModel().select(0);
            where.valueProperty().addListener((o, a, b) -> {
                String text = fc.getText().isEmpty() ? fr.getText().isEmpty() ? hr.getText() : fr.getText() : fc.getText();
                for (TextField t : all) {
                    t.setText("");
                }
                int i = where.getSelectionModel().getSelectedIndex();
                (i == 0 ? fc : i == 1 ? fr : hr).setText(text);
            });
            g.addRow(r++, label("design.numbers.format"), format);
            g.addRow(r++, label("design.numbers.where"), where);
        }
        boolean prefill = initial != null && !numbersOnly;
        if (prefill) {
            hl.setText(initial.headerLeft());
            hc.setText(initial.headerCenter());
            hr.setText(initial.headerRight());
            fl.setText(initial.footerLeft());
            fc.setText(initial.footerCenter());
            fr.setText(initial.footerRight());
        }
        ComboBox<String> font = fontBox(prefill && initial.family() != null ? initial.family() : "Arial");
        Spinner<Double> size = new Spinner<>(5, 48, prefill && initial.size() > 0 ? initial.size() : 10, 0.5);
        size.setEditable(true);
        ColorPicker color = new ColorPicker(prefill ? Color.color(clamp(initial.rgb()[0]), clamp(initial.rgb()[1]),
                clamp(initial.rgb()[2])) : Color.web("#404040"));
        Spinner<Double> margin = new Spinner<>(6.0, 144.0, prefill && initial.margin() > 0 ? initial.margin() : 30.0,
                2.0);
        margin.setEditable(true);
        HBox look = new HBox(8, font, size, color);
        HBox.setHgrow(font, Priority.ALWAYS);
        g.addRow(r++, label("design.font"), look);
        g.addRow(r++, label("design.margin"), margin);
        PageChoice pages = new PageChoice(current);
        g.addRow(r, label("design.applyTo"), pages.node);
        return show(d, g, new Label(), () -> new Request<>(new PageDesignService.HeaderFooter(hl.getText(), hc.getText(),
                hr.getText(), fl.getText(), fc.getText(), fr.getText(), font.getValue(), size.getValue(),
                EditStyle.rgb(color.getValue()), margin.getValue()), pages.pages(pageCount)));
    }

    private static double clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    public static Optional<Request<PageDesignService.Watermark>> watermark(int pageCount, int current) {
        Dialog<Request<PageDesignService.Watermark>> d = dialog("design.wm.title", "design.wm.header");
        GridPane g = grid();
        ToggleGroup src = new ToggleGroup();
        RadioButton textSrc = new RadioButton(I18n.t("design.wm.text"));
        RadioButton fileSrc = new RadioButton(I18n.t("design.wm.file"));
        textSrc.setToggleGroup(src);
        fileSrc.setToggleGroup(src);
        textSrc.setSelected(true);
        TextField text = new TextField(I18n.t("design.wm.default"));
        Button choose = new Button(I18n.t("design.wm.choose"));
        Label fileName = new Label();
        byte[][] image = new byte[1][];
        choose.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.images"), "*.png", "*.jpg",
                    "*.jpeg", "*.gif", "*.bmp"));
            fc.setInitialDirectory(AppPrefs.lastDirectory().toFile());
            File f = fc.showOpenDialog(d.getDialogPane().getScene().getWindow());
            if (f != null) {
                try {
                    image[0] = Files.readAllBytes(f.toPath());
                    fileName.setText(f.getName());
                    fileSrc.setSelected(true);
                } catch (IOException ex) {
                    fileName.setText(ex.getMessage());
                }
            }
        });
        text.disableProperty().bind(fileSrc.selectedProperty());
        ComboBox<String> font = fontBox("Arial");
        Spinner<Double> size = new Spinner<>(8.0, 300.0, 72.0, 2.0);
        size.setEditable(true);
        ColorPicker color = new ColorPicker(Color.web("#c62828"));
        Slider opacity = new Slider(0.05, 1, 0.3);
        opacity.setShowTickLabels(false);
        Label opacityValue = new Label();
        opacityValue.textProperty().bind(opacity.valueProperty().multiply(100).asString("%.0f %%"));
        Slider rotation = new Slider(-90, 90, 45);
        rotation.setMajorTickUnit(45);
        rotation.setShowTickMarks(true);
        rotation.setSnapToTicks(false);
        Label rotationValue = new Label();
        rotationValue.textProperty().bind(rotation.valueProperty().asString("%.0f°"));
        Slider scale = new Slider(0.1, 1, 0.5);
        RadioButton onTop = new RadioButton(I18n.t("design.wm.onTop"));
        RadioButton behind = new RadioButton(I18n.t("design.wm.behind"));
        ToggleGroup where = new ToggleGroup();
        onTop.setToggleGroup(where);
        behind.setToggleGroup(where);
        onTop.setSelected(true);
        int r = 0;
        g.addRow(r++, textSrc, text);
        g.addRow(r++, fileSrc, new HBox(8, choose, fileName));
        HBox look = new HBox(8, font, size, color);
        HBox.setHgrow(font, Priority.ALWAYS);
        g.addRow(r++, label("design.font"), look);
        g.addRow(r++, label("design.wm.opacity"), new HBox(8, opacity, opacityValue));
        g.addRow(r++, label("design.wm.rotation"), new HBox(8, rotation, rotationValue));
        g.addRow(r++, label("design.wm.scale"), scale);
        g.addRow(r++, label("design.wm.location"), new HBox(12, onTop, behind));
        PageChoice pages = new PageChoice(current);
        g.addRow(r, label("design.applyTo"), pages.node);
        return show(d, g, new Label(), () -> {
            if (fileSrc.isSelected() && image[0] == null) {
                throw new IllegalArgumentException(I18n.t("design.wm.noFile"));
            }
            if (textSrc.isSelected() && text.getText().isBlank()) {
                throw new IllegalArgumentException(I18n.t("design.wm.noText"));
            }
            return new Request<>(new PageDesignService.Watermark(text.getText(), fileSrc.isSelected() ? image[0] : null,
                    font.getValue(), size.getValue(), EditStyle.rgb(color.getValue()), opacity.getValue(),
                    rotation.getValue(), behind.isSelected(), scale.getValue()), pages.pages(pageCount));
        });
    }

    /** Background colour: returns {r, g, b, opacity}. */
    public static Optional<Request<float[]>> background(int pageCount, int current) {
        Dialog<Request<float[]>> d = dialog("design.bg.title", "design.bg.header");
        GridPane g = grid();
        ColorPicker color = new ColorPicker(Color.web("#fff8e1"));
        Slider opacity = new Slider(0.05, 1, 1);
        PageChoice pages = new PageChoice(current);
        g.addRow(0, label("design.bg.color"), color);
        g.addRow(1, label("design.wm.opacity"), opacity);
        g.addRow(2, label("design.applyTo"), pages.node);
        return show(d, g, new Label(), () -> {
            Color c = color.getValue();
            return new Request<>(new float[] {(float) c.getRed(), (float) c.getGreen(), (float) c.getBlue(),
                (float) opacity.getValue()}, pages.pages(pageCount));
        });
    }

    /** Crop margins in points as displayed: {top, right, bottom, left}. */
    public static Optional<Request<double[]>> crop(int pageCount, int current) {
        Dialog<Request<double[]>> d = dialog("design.crop.title", "design.crop.header");
        GridPane g = grid();
        Spinner<Double> top = new Spinner<>(0.0, 1000.0, 0.0, 6.0);
        Spinner<Double> right = new Spinner<>(0.0, 1000.0, 0.0, 6.0);
        Spinner<Double> bottom = new Spinner<>(0.0, 1000.0, 0.0, 6.0);
        Spinner<Double> left = new Spinner<>(0.0, 1000.0, 0.0, 6.0);
        for (Spinner<Double> s : List.of(top, right, bottom, left)) {
            s.setEditable(true);
            s.setPrefWidth(100);
        }
        ComboBox<String> unit = new ComboBox<>(FXCollections.observableArrayList("pt", "mm", "in"));
        unit.setValue("mm");
        PageChoice pages = new PageChoice(current);
        g.addRow(0, label("design.crop.top"), top);
        g.addRow(1, label("design.crop.bottom"), bottom);
        g.addRow(2, label("design.crop.left"), left);
        g.addRow(3, label("design.crop.right"), right);
        g.addRow(4, label("design.crop.unit"), unit);
        g.addRow(5, label("design.applyTo"), pages.node);
        return show(d, g, new Label(), () -> {
            double f = switch (unit.getValue()) {
                case "mm" -> 72 / 25.4;
                case "in" -> 72;
                default -> 1;
            };
            return new Request<>(new double[] {top.getValue() * f, right.getValue() * f, bottom.getValue() * f,
                left.getValue() * f}, pages.pages(pageCount));
        });
    }
}
