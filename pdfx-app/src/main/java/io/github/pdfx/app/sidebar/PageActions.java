package io.github.pdfx.app.sidebar;

import java.util.List;

/** Page organization operations offered by the thumbnails panel. */
public interface PageActions {

    void rotatePages(List<Integer> pages, int delta);

    void deletePages(List<Integer> pages);

    void insertBlankPage(int index);

    void insertPagesFromFile(int index);

    void extractPages(List<Integer> pages);

    void movePages(List<Integer> pages, int targetIndex);

    boolean canAssemble();
}
