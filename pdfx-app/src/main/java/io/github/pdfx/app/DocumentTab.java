package io.github.pdfx.app;

import io.github.pdfx.app.viewer.DocumentContext;
import io.github.pdfx.core.document.PdfSession;
import java.util.function.Consumer;
import javafx.scene.control.Tab;
import javafx.scene.control.Tooltip;

/** A tab holding one open document. */
public final class DocumentTab extends Tab {

    private final DocumentContext ctx;
    private final DocumentView view;

    public DocumentTab(PdfSession session, Consumer<String> status, Runnable stateChanged) {
        this.ctx = new DocumentContext(session);
        this.view = new DocumentView(ctx, status, stateChanged);
        setContent(view);
        setGraphic(Icons.pdf(16));
        ctx.undoStateProperty().addListener((o, a, b) -> updateTitle());
        ctx.addDocumentListener(c -> updateTitle());
        updateTitle();
    }

    public DocumentContext context() {
        return ctx;
    }

    public DocumentView view() {
        return view;
    }

    public PdfSession session() {
        return ctx.session();
    }

    public boolean isDirty() {
        return ctx.undoStateProperty().get().dirty();
    }

    void updateTitle() {
        String name = ctx.session().displayName();
        setText(isDirty() ? name + " •" : name);
        String path = ctx.session().file().toString();
        if (getTooltip() == null) {
            setTooltip(new Tooltip(path));
        } else if (!path.equals(getTooltip().getText())) {
            getTooltip().setText(path); // reuse: this runs on every state change
        }
    }

    void dispose() {
        view.dispose();
        ctx.session().closeAsync();
    }
}
