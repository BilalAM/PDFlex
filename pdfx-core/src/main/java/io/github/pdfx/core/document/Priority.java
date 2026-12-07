package io.github.pdfx.core.document;

/** Job priorities for {@link DocumentWorker}. Lower runs first. */
public final class Priority {
    public static final int EDIT = 0;
    public static final int UI_QUERY = 5;
    public static final int RENDER_VISIBLE = 10;
    public static final int RENDER_PREFETCH = 20;
    public static final int SEARCH = 25;
    public static final int THUMBNAIL = 30;
    public static final int TEXT_PRELOAD = 35;
    public static final int BACKGROUND = 40;

    private Priority() {
    }
}
