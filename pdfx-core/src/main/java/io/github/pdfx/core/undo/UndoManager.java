package io.github.pdfx.core.undo;

import io.github.pdfx.core.document.PdfSession;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Undo/redo stacks plus "dirty" tracking. All mutating methods must run on the document worker
 * ({@link PdfSession#execute(Command)} takes care of that); listeners are notified on the worker.
 */
public final class UndoManager {

    /** Snapshot of the state for UI binding. */
    public record State(boolean canUndo, String undoName, boolean canRedo, String redoName, boolean dirty) {
    }

    public interface Listener {
        void stateChanged(State state);
    }

    private final int limit;
    private final Deque<Command> undo = new ArrayDeque<>();
    private final Deque<Command> redo = new ArrayDeque<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** Position in history that corresponds to the saved file; -1 = unreachable. */
    private int cleanIndex;
    private int index;
    /** Set by irreversible changes; cleared on save. */
    private boolean forcedDirty;
    /** Counts every change (do, undo, redo): autosave writes a copy only when it moved. */
    private volatile long changes;

    /** A number that changes whenever the document changes. */
    public long changeCount() {
        return changes;
    }

    public UndoManager(int limit) {
        this.limit = limit;
    }

    public void addListener(Listener l) {
        listeners.add(l);
        l.stateChanged(state());
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public void execute(PdfSession session, Command command) throws Exception {
        session.worker().checkThread();
        command.execute(session);
        if (!redo.isEmpty()) {
            if (cleanIndex > index) {
                cleanIndex = -1; // the saved state lived in the redo branch that is now discarded
            }
            redo.clear();
        }
        Command top = undo.peek();
        // never merge into the step that leads away from the saved state, or "dirty" would be lost
        boolean merged = top != null && index != cleanIndex && top.mergeWith(command);
        if (!merged) {
            undo.push(command);
            index++;
            if (undo.size() > limit) {
                undo.removeLast(); // oldest step; positions below index-limit become unreachable
            }
        }
        fire();
    }

    /** Records a change that cannot be undone: history is cleared and the document is dirty. */
    public void irreversibleChange(PdfSession session) {
        session.worker().checkThread();
        undo.clear();
        redo.clear();
        index = 0;
        cleanIndex = -1;
        forcedDirty = true;
        fire();
    }

    public void undo(PdfSession session) throws Exception {
        session.worker().checkThread();
        Command c = undo.peek();
        if (c == null) {
            return;
        }
        c.undo(session);
        undo.pop();
        redo.push(c);
        index--;
        fire();
    }

    public void redo(PdfSession session) throws Exception {
        session.worker().checkThread();
        Command c = redo.peek();
        if (c == null) {
            return;
        }
        c.execute(session);
        redo.pop();
        undo.push(c);
        index++;
        fire();
    }

    /** Called after a save that kept the in-memory document: history stays, the current state is clean. */
    public void markSaved() {
        cleanIndex = index;
        forcedDirty = false;
        fire();
    }

    /** Called after a successful save that re-opened the document: history is reset. */
    public void reset() {
        undo.clear();
        redo.clear();
        index = 0;
        cleanIndex = 0;
        forcedDirty = false;
        fire();
    }

    public State state() {
        Command u = undo.peek();
        Command r = redo.peek();
        return new State(u != null, u == null ? null : u.name(), r != null, r == null ? null : r.name(), isDirty());
    }

    public boolean isDirty() {
        return forcedDirty || index != cleanIndex;
    }

    private void fire() {
        changes++;
        State s = state();
        for (Listener l : listeners) {
            l.stateChanged(s);
        }
    }
}
