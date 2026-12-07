package io.github.pdfx.core.undo;

import io.github.pdfx.core.document.PdfSession;
import java.util.ArrayList;
import java.util.List;

/** Executes children in order and undoes them in reverse order. */
public final class CompoundCommand implements Command {

    private final String name;
    private final List<Command> children;

    public CompoundCommand(String name, List<? extends Command> children) {
        this.name = name;
        this.children = new ArrayList<>(children);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void execute(PdfSession session) throws Exception {
        int done = 0;
        try {
            for (Command c : children) {
                c.execute(session);
                done++;
            }
        } catch (Exception e) {
            // roll back what already happened so the document stays consistent
            for (int i = done - 1; i >= 0; i--) {
                try {
                    children.get(i).undo(session);
                } catch (Exception suppressed) {
                    e.addSuppressed(suppressed);
                }
            }
            throw e;
        }
    }

    @Override
    public void undo(PdfSession session) throws Exception {
        for (int i = children.size() - 1; i >= 0; i--) {
            children.get(i).undo(session);
        }
    }
}
