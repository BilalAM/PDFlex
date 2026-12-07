package io.github.pdfx.app;

import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.app.viewer.PageLayout;
import io.github.pdfx.app.viewer.PdfViewport;
import io.github.pdfx.core.geom.PageInfo;
import java.util.List;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The floating page and zoom controls in the bottom-right corner of the document (as in Acrobat): page
 * number field, previous/next, zoom out/in, zoom menu with fit options, and the page display menu.
 */
public final class PageControls extends VBox {

    private final PdfViewport viewport;
    private final DocumentContext ctx;
    private final TextField pageField = new TextField();
    private final TextField zoomField = new TextField();
    private final Label pageCount = new Label();
    private final MenuButton zoomMenu = new MenuButton();

    public PageControls(DocumentContext ctx, PdfViewport viewport) {
        super(6);
        this.ctx = ctx;
        this.viewport = viewport;
        getStyleClass().add("page-controls");
        setPickOnBounds(false);
        setAlignment(Pos.BOTTOM_RIGHT);
        setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);

        pageField.setPrefColumnCount(3);

        pageField.setAlignment(Pos.CENTER);
        pageField.getStyleClass().add("page-field");
        pageField.setTooltip(new Tooltip(I18n.t("toolbar.page")));
        pageField.setOnAction(e -> {
            goTo(pageField.getText().strip());
            viewport.scrollPane().requestFocus();
        });
        pageField.focusedProperty().addListener((o, a, b) -> {
            if (!b) {
                update();
            }
        });
        pageCount.getStyleClass().add("page-count");
        Button prev = small(Icons.CHEVRON_DOWN, "menu.go.next", viewport::nextPage);
        Button next = small("mdi2c-chevron-up", "menu.go.previous", viewport::previousPage);
        HBox pages = new HBox(2, next, prev, pageField, pageCount);
        pages.setAlignment(Pos.CENTER);
        pages.getStyleClass().add("page-controls-group");

        Button out = small(Icons.ZOOM_OUT, "menu.view.zoomOut", viewport::zoomOut);
        Button in = small(Icons.ZOOM_IN, "menu.view.zoomIn", viewport::zoomIn);
        zoomMenu.getStyleClass().addAll("flat", "zoom-menu");
        zoomMenu.setTooltip(new Tooltip(I18n.t("toolbar.zoom")));
        Fx.keyboardOnlyFocus(zoomMenu);
        MenuItem fitPage = new MenuItem(I18n.t("zoom.FIT_PAGE"));
        fitPage.setOnAction(e -> viewport.zoomModeProperty().set(PdfViewport.ZoomMode.FIT_PAGE));
        MenuItem fitWidth = new MenuItem(I18n.t("zoom.FIT_WIDTH"));
        fitWidth.setOnAction(e -> viewport.zoomModeProperty().set(PdfViewport.ZoomMode.FIT_WIDTH));
        MenuItem actual = new MenuItem(I18n.t("zoom.ACTUAL_SIZE"));
        actual.setOnAction(e -> viewport.zoomModeProperty().set(PdfViewport.ZoomMode.ACTUAL_SIZE));
        zoomMenu.getItems().addAll(fitPage, fitWidth, actual, new SeparatorMenuItem());
        for (double z : List.of(0.5, 0.75, 1.0, 1.25, 1.5, 2.0, 3.0, 4.0)) {
            MenuItem m = new MenuItem(Math.round(z * 100) + "%");
            m.setOnAction(e -> {
                viewport.zoomModeProperty().set(PdfViewport.ZoomMode.CUSTOM);
                viewport.setZoom(z);
            });
            zoomMenu.getItems().add(m);
        }
        // a percentage can be typed (as in Acrobat), or chosen from the list
        zoomField.setPrefColumnCount(4);
        zoomField.setAlignment(Pos.CENTER);
        zoomField.getStyleClass().add("page-field");
        zoomField.setTooltip(new Tooltip(I18n.t("toolbar.zoom")));
        zoomField.setOnAction(e -> {
            try {
                double z = Double.parseDouble(zoomField.getText().replace("%", "").replace(',', '.').strip()) / 100;
                if (z >= 0.1 && z <= 16) {
                    viewport.zoomModeProperty().set(PdfViewport.ZoomMode.CUSTOM);
                    viewport.setZoom(z);
                }
            } catch (NumberFormatException ignored) {
                // not a number: shown again as it was
            }
            update();
            viewport.scrollPane().requestFocus();
        });
        zoomField.focusedProperty().addListener((o, a, b) -> {
            if (!b) {
                update();
            }
        });
        HBox zoom = new HBox(2, out, zoomField, zoomMenu, in);
        zoom.setAlignment(Pos.CENTER);
        zoom.getStyleClass().add("page-controls-group");

        MenuButton display = new MenuButton(null, Icons.icon(Icons.TWO_PAGE, 16));
        display.getStyleClass().addAll("flat", "page-display-menu");
        display.setTooltip(new Tooltip(I18n.t("toolbar.pageDisplay")));
        Fx.keyboardOnlyFocus(display);
        ToggleGroup layouts = new ToggleGroup();
        for (PageLayout.Mode m : PageLayout.Mode.values()) {
            RadioMenuItem item = new RadioMenuItem(I18n.t("layout." + m.name()));
            item.setToggleGroup(layouts);
            item.setSelected(viewport.layoutModeProperty().get() == m);
            item.setOnAction(e -> viewport.layoutModeProperty().set(m));
            viewport.layoutModeProperty().addListener((o, a, b) -> item.setSelected(b == m));
            display.getItems().add(item);
        }
        MenuItem rotate = new MenuItem(I18n.t("menu.view.rotateCw"), Icons.icon(Icons.ROTATE_CW, 16));
        rotate.setOnAction(e -> viewport.rotateView(90));
        display.getItems().addAll(new SeparatorMenuItem(), rotate);

        HBox bar = new HBox(6, pages, zoom, display);
        bar.setAlignment(Pos.CENTER_RIGHT);
        bar.getStyleClass().add("page-controls-bar");
        getChildren().add(bar);

        viewport.currentPageProperty().addListener((o, a, b) -> update());
        viewport.zoomProperty().addListener((o, a, b) -> update());
        ctx.addDocumentListener(c -> update());
        update();
    }

    private Button small(String icon, String tipKey, Runnable r) {
        Button b = new Button(null, Icons.icon(icon, 16));
        b.getStyleClass().addAll("flat", "page-controls-button");
        b.setTooltip(new Tooltip(I18n.t(tipKey)));
        Fx.keyboardOnlyFocus(b);
        b.setCursor(Cursor.HAND);
        b.setOnAction(e -> r.run());
        return b;
    }

    private void goTo(String s) {
        List<PageInfo> pages = ctx.pages();
        for (PageInfo p : pages) {
            if (p.label().equals(s)) {
                viewport.goToPage(p.index());
                return;
            }
        }
        try {
            int n = Integer.parseInt(s);
            viewport.goToPage(Math.max(1, Math.min(n, pages.size())) - 1);
        } catch (NumberFormatException ex) {
            update();
        }
    }

    private void update() {
        int count = ctx.pages().size();
        int page = Math.min(viewport.currentPageProperty().get(), Math.max(0, count - 1));
        if (!pageField.isFocused()) {
            pageField.setText(count == 0 ? "" : ctx.pages().get(page).label());
        }
        // "iv (4 of 120)" when the pages have their own names, as Acrobat shows it
        String label = count == 0 ? "" : ctx.pages().get(page).label();
        boolean named = count > 0 && !label.equals(String.valueOf(page + 1));
        pageCount.setText(named ? I18n.t("toolbar.pageOf", page + 1, count) : "/ " + count);
        if (!zoomField.isFocused()) {
            zoomField.setText(Math.round(viewport.zoomProperty().get() * 100) + "%");
        }
        zoomMenu.setText(null);
    }
}
