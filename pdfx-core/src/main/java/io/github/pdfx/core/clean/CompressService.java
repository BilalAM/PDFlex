package io.github.pdfx.core.clean;

import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.undo.Command;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

/**
 * Reduce file size (Acrobat: Compress a PDF): large photos are scaled down to a resolution that is enough
 * for screen and office printing and saved as JPEG; transparency masks are kept. Only images that get
 * clearly smaller are replaced. Undoable; the next save rewrites the file so the old images are gone.
 */
public final class CompressService {

    /** @param dpi maximum resolution relative to the page size; quality 0..1 (JPEG) */
    public record Options(int dpi, float quality) {
        public static final Options MEDIUM = new Options(150, 0.75f);
    }

    /** Bytes of image data before and after, and how many images were made smaller. */
    public record Result(long before, long after, int images) {
    }

    private CompressService() {
    }

    /** The command; {@link #lastResult} tells what it did. */
    public static CompressCommand compress(Options o) {
        return new CompressCommand(o);
    }

    public static final class CompressCommand implements Command {
        private final Options options;
        private final List<Object[]> replaced = new ArrayList<>(); // resources dict, name, old value
        private Result result = new Result(0, 0, 0);

        CompressCommand(Options options) {
            this.options = options;
        }

        public Result lastResult() {
            return result;
        }

        @Override
        public String name() {
            return "Reduce File Size";
        }

        @Override
        public void execute(PdfSession s) throws IOException {
            replaced.clear();
            PDDocument doc = s.document();
            long[] sizes = {0, 0};
            int[] count = {0};
            Map<COSBase, PDImageXObject> done = new IdentityHashMap<>(); // shared images are converted once
            for (PDPage page : doc.getPages()) {
                double pageInches = Math.max(page.getCropBox().getWidth(), page.getCropBox().getHeight()) / 72.0;
                compress(doc, page.getResources(), pageInches, done, sizes, count, 0);
            }
            result = new Result(sizes[0], sizes[1], count[0]);
            if (count[0] > 0) {
                s.requireFullRewrite();
                for (int i = 0; i < s.pageCount(); i++) {
                    s.pageContentChanged(i);
                }
            }
        }

        private void compress(PDDocument doc, PDResources res, double pageInches, Map<COSBase, PDImageXObject> done,
                              long[] sizes, int[] count, int depth) throws IOException {
            if (res == null || depth > 4) {
                return;
            }
            for (COSName name : res.getXObjectNames()) {
                PDXObject x;
                try {
                    x = res.getXObject(name);
                } catch (IOException | RuntimeException e) {
                    continue;
                }
                if (x instanceof PDFormXObject form) {
                    compress(doc, form.getResources(), pageInches, done, sizes, count, depth + 1);
                    continue;
                }
                if (!(x instanceof PDImageXObject img) || img.isStencil()) {
                    continue;
                }
                COSStream stream = img.getCOSObject();
                COSDictionary dict = res.getCOSObject().getCOSDictionary(COSName.XOBJECT);
                PDImageXObject smaller = done.get(stream);
                if (smaller == null && !done.containsKey(stream)) {
                    smaller = smaller(doc, img, pageInches);
                    done.put(stream, smaller);
                    if (smaller != null) {
                        sizes[0] += stream.getLength();
                        sizes[1] += smaller.getCOSObject().getLength();
                        count[0]++;
                    }
                }
                if (smaller != null && dict != null) {
                    replaced.add(new Object[] {dict, name, dict.getItem(name)});
                    dict.setItem(name, smaller);
                }
            }
        }

        /** A smaller JPEG version, or null if it would not be clearly smaller (or cannot be made). */
        private PDImageXObject smaller(PDDocument doc, PDImageXObject img, double pageInches) {
            try {
                long oldLen = img.getCOSObject().getLength();
                if (oldLen < 30_000) {
                    return null; // small images are not worth it
                }
                String filter = img.getSuffix();
                if ("jpx".equals(filter) || "jb2".equals(filter) || img.getBitsPerComponent() == 1) {
                    return null; // already efficient (JPEG 2000, JBIG2, black & white)
                }
                BufferedImage bi = img.getImage();
                int maxPx = (int) Math.round(pageInches * options.dpi());
                double scale = Math.min(1, (double) maxPx / Math.max(bi.getWidth(), bi.getHeight()));
                int w = Math.max(1, (int) Math.round(bi.getWidth() * scale));
                int h = Math.max(1, (int) Math.round(bi.getHeight() * scale));
                boolean gray = img.getColorSpace().getNumberOfComponents() == 1;
                BufferedImage out = new BufferedImage(w, h, gray ? BufferedImage.TYPE_BYTE_GRAY : BufferedImage.TYPE_INT_RGB);
                Graphics2D g = out.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(bi, 0, 0, w, h, null);
                g.dispose();
                PDImageXObject jpeg = JPEGFactory.createFromImage(doc, out, options.quality());
                if (jpeg.getCOSObject().getLength() > oldLen * 0.8) {
                    return null;
                }
                COSBase mask = img.getCOSObject().getDictionaryObject(COSName.SMASK);
                if (mask != null) {
                    jpeg.getCOSObject().setItem(COSName.SMASK, mask); // keep transparency
                }
                return jpeg;
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        @Override
        public void undo(PdfSession s) {
            for (int i = replaced.size() - 1; i >= 0; i--) {
                Object[] r = replaced.get(i);
                ((COSDictionary) r[0]).setItem((COSName) r[1], (COSBase) r[2]);
            }
            for (int i = 0; i < s.pageCount(); i++) {
                s.pageContentChanged(i);
            }
        }
    }
}
