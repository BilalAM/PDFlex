package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.content.PageDesignService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PageDesignTest {

    @TempDir
    Path dir;

    private PdfSession session;

    @AfterEach
    void close() {
        if (session != null) {
            session.close();
        }
    }

    private <T> T on(PdfSession.DocTask<T> task) throws Exception {
        return session.submit(Priority.EDIT, task).get(60, TimeUnit.SECONDS);
    }

    private String text(int page) throws Exception {
        return on(s -> s.pageText(page)).text();
    }

    private static int count(String s, String part) {
        int n = 0;
        for (int i = s.indexOf(part); i >= 0; i = s.indexOf(part, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void pageNumbersAreAddedUpdatedAndRemoved() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 3), null);
        List<Integer> all = List.of(0, 1, 2);
        session.execute(PageDesignService.headerFooter(all,
                PageDesignService.HeaderFooter.pageNumbers("Page {page} of {pages}"))).get(30, TimeUnit.SECONDS);
        assertThat(text(1)).contains("Page 2 of 3");
        // applying again replaces instead of adding a second copy
        session.execute(PageDesignService.headerFooter(all,
                PageDesignService.HeaderFooter.pageNumbers("{page}/{pages}"))).get(30, TimeUnit.SECONDS);
        assertThat(text(2)).contains("3/3").doesNotContain("Page 3 of 3");
        boolean has = on(s -> PageDesignService.has(s, PageDesignService.Kind.HEADER_FOOTER));
        assertThat(has).isTrue();
        session.execute(PageDesignService.remove(all, PageDesignService.Kind.HEADER_FOOTER)).get(30, TimeUnit.SECONDS);
        assertThat(text(2)).doesNotContain("3/3");
        session.undo().get(30, TimeUnit.SECONDS);
        assertThat(text(2)).contains("3/3");
    }

    @Test
    void watermarkBackgroundAndCrop() throws Exception {
        session = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 2), null);
        List<Integer> all = List.of(0, 1);
        session.execute(PageDesignService.watermark(all, new PageDesignService.Watermark("CONFIDENTIAL", null, "Arial",
                60, new float[] {1, 0, 0}, 0.3, 45, false, 0.5))).get(30, TimeUnit.SECONDS);
        assertThat(count(text(0), "CONFIDENTIAL")).isEqualTo(1);
        session.execute(PageDesignService.background(all, new float[] {1, 1, 0.8f}, 1)).get(30, TimeUnit.SECONDS);
        assertThat(text(0)).contains("Page 1"); // the page text is still there, on top of the background
        double before = on(s -> (double) s.page(0).getCropBox().getHeight());
        session.execute(PageDesignService.crop(List.of(0), 36, 0, 36, 0)).get(30, TimeUnit.SECONDS);
        double cropped = on(s -> (double) s.page(0).getCropBox().getHeight());
        assertThat(cropped).isEqualTo(before - 72, org.assertj.core.api.Assertions.within(0.01));
        session.undo().get(30, TimeUnit.SECONDS);
        double restored = on(s -> (double) s.page(0).getCropBox().getHeight());
        assertThat(restored).isEqualTo(before, org.assertj.core.api.Assertions.within(0.01));
    }
}
