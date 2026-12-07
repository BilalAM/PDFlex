package io.github.pdfx.core;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.geom.Box;
import io.github.pdfx.core.nav.LinkInfo;
import io.github.pdfx.core.nav.LinkService;
import io.github.pdfx.core.nav.NavigationService;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinkTest {

    @TempDir
    Path dir;

    @Test
    void addEditRemoveAndUndo() throws Exception {
        try (PdfSession s = PdfSession.open(TestPdfs.textDocument(dir, "a.pdf", 3), null)) {
            Box r = new Box(100, 100, 200, 120);
            s.execute(LinkService.add(1, r, LinkService.Target.web("example.org"))).get(30, TimeUnit.SECONDS);
            List<LinkInfo> links = s.submit(Priority.EDIT, x -> NavigationService.links(x, 1)).get();
            assertThat(links).hasSize(1);
            assertThat(links.get(0).uri()).isEqualTo("https://example.org");
            s.execute(LinkService.update(1, r, LinkService.Target.page(2))).get(30, TimeUnit.SECONDS);
            links = s.submit(Priority.EDIT, x -> NavigationService.links(x, 1)).get();
            assertThat(links.get(0).destination().pageIndex()).isEqualTo(2);
            s.execute(LinkService.remove(1, r)).get(30, TimeUnit.SECONDS);
            assertThat(s.submit(Priority.EDIT, x -> NavigationService.links(x, 1)).get()).isEmpty();
            s.undo().get(30, TimeUnit.SECONDS);
            s.undo().get(30, TimeUnit.SECONDS);
            links = s.submit(Priority.EDIT, x -> NavigationService.links(x, 1)).get();
            assertThat(links.get(0).uri()).isEqualTo("https://example.org");
        }
    }
}
