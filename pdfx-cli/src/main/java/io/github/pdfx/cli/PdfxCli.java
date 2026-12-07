package io.github.pdfx.cli;

import io.github.pdfx.core.clean.SanitizeService;
import io.github.pdfx.core.document.PdfSession;
import io.github.pdfx.core.document.Priority;
import io.github.pdfx.core.meta.DocumentService;
import io.github.pdfx.core.pages.PageService;
import io.github.pdfx.core.security.SecurityService;
import java.io.PrintStream;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Command line interface: {@code pdfx-cli <command> [options]}. Exit codes: 0 ok, 1 error, 2 usage.
 */
public final class PdfxCli {

    static final String USAGE = """
            Usage: pdfx-cli <command> [options]

            Commands:
              info <file> [--password P]                      Document properties
              text <file> [--pages 1-3] [--out file.txt]        Extract text
              combine <out.pdf> <in1.pdf> <in2.pdf>... [--no-bookmarks]
                                                              Combine files (one bookmark per file)
              extract <file> --pages 1-3,7 --out out.pdf      Extract pages
              split <file> (--every N | --at 4,10 | --bookmarks) [--dir DIR]
                                                              Split into several files
              rotate <file> --pages 1-3 --degrees 90 [--out out.pdf]
              delete <file> --pages 2,4 [--out out.pdf]       Delete pages
              protect <file> --owner P [--user P] [--no-print] [--no-copy] [--no-modify] [--out out.pdf]
                                                              Encrypt with AES-256
              decrypt <file> --password OWNER [--out out.pdf]  Remove security
              sanitize <file> [--comments] [--bookmarks] [--out out.pdf]
                                                              Remove metadata, JavaScript and attachments
              samples <dir>                                   Create sample forms and complex documents
              help                                            Show this help

            Without --out, commands that modify a document write <name>-<command>.pdf next to it.
            """;

    private final PrintStream out;
    private final PrintStream err;

    PdfxCli(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    public static void main(String[] args) {
        System.exit(new PdfxCli(System.out, System.err).run(args));
    }

    int run(String[] argv) {
        if (argv.length == 0 || argv[0].equals("help") || argv[0].equals("--help") || argv[0].equals("-h")) {
            out.print(USAGE);
            return argv.length == 0 ? 2 : 0;
        }
        Args a;
        try {
            a = Args.parse(argv);
            a.checkOptions();
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 2;
        }
        try {
            switch (a.command) {
                case "info" -> info(a);
                case "text" -> text(a);
                case "combine" -> combine(a);
                case "extract" -> extract(a);
                case "split" -> split(a);
                case "rotate" -> rotate(a);
                case "delete" -> delete(a);
                case "protect" -> protect(a);
                case "decrypt" -> decrypt(a);
                case "sanitize" -> sanitize(a);
                case "samples" -> {
                    if (a.positional.isEmpty()) {
                        throw new IllegalArgumentException("samples needs a target folder");
                    }
                    for (var sample : io.github.pdfx.core.samples.SampleFactory.createAll(Path.of(a.positional.get(0)))) {
                        out.println(sample.file() + (sample.password() != null ? "  (password: " + sample.password()
                                + ")" : "") + "  - " + sample.description());
                    }
                }
                default -> {
                    err.println("Unknown command: " + a.command);
                    err.print(USAGE);
                    return 2;
                }
            }
            return 0;
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            return 2;
        } catch (Exception e) {
            Throwable c = e;
            while ((c instanceof ExecutionException || c instanceof java.util.concurrent.CompletionException)
                    && c.getCause() != null) {
                c = c.getCause();
            }
            err.println("Error: " + (c.getMessage() != null ? c.getMessage() : c.getClass().getSimpleName()));
            // bad input (ranges, options) is a usage error even when found while processing
            return c instanceof IllegalArgumentException || c instanceof SecurityException ? 2 : 1;
        }
    }

    // ------------------------------------------------------------------ commands

    private void info(Args a) throws Exception {
        try (PdfSession s = open(a)) {
            DocumentService.Properties p = on(s, DocumentService::properties);
            print("Title", p.metadata().title());
            print("Author", p.metadata().author());
            print("Subject", p.metadata().subject());
            print("Keywords", p.metadata().keywords());
            for (Map.Entry<String, String> e : p.description().entrySet()) {
                print(e.getKey(), e.getValue());
            }
            out.println("Fonts:");
            for (String f : p.fonts()) {
                out.println("  " + f);
            }
        }
    }

    private void print(String k, String v) {
        out.printf("%-14s %s%n", k + ":", v == null ? "" : v);
    }

    private void text(Args a) throws Exception {
        try (PdfSession s = open(a)) {
            String text = on(s, x -> {
                if (!x.permissions().canCopy()) {
                    throw new SecurityException("The document's security settings do not allow copying its text");
                }
                PDFTextStripper st = new PDFTextStripper();
                st.setSortByPosition(true);
                StringWriter w = new StringWriter();
                if (a.has("pages")) {
                    // each selected page in the order given ("1,5" means pages 1 and 5, not 1 to 5)
                    for (int page : PageService.parseRanges(a.get("pages"), x.pageCount())) {
                        st.setStartPage(page + 1);
                        st.setEndPage(page + 1);
                        st.writeText(x.document(), w);
                    }
                } else {
                    st.writeText(x.document(), w);
                }
                return w.toString();
            });
            if (a.has("out")) {
                Files.writeString(Path.of(a.get("out")), text);
                out.println("Wrote " + a.get("out"));
            } else {
                out.print(text);
            }
        }
    }

    private void combine(Args a) throws Exception {
        if (a.positional.size() < 3) {
            throw new IllegalArgumentException("combine needs an output file and at least two input files");
        }
        Path target = Path.of(a.positional.get(0));
        List<Path> inputs = new ArrayList<>();
        for (String f : a.positional.subList(1, a.positional.size())) {
            Path p = Path.of(f);
            requireFile(p);
            inputs.add(p);
        }
        PageService.merge(inputs, target, !a.flag("no-bookmarks"), f -> a.get("password", ""));
        out.println("Combined " + inputs.size() + " files into " + target);
    }

    private void extract(Args a) throws Exception {
        try (PdfSession s = open(a)) {
            List<Integer> pages = PageService.parseRanges(a.require("pages"), s.pageCount());
            Path target = Path.of(a.require("out"));
            on(s, x -> {
                PageService.extract(x, pages, target.toFile());
                return null;
            });
            out.println("Extracted " + pages.size() + " page(s) to " + target);
        }
    }

    private void split(Args a) throws Exception {
        try (PdfSession s = open(a)) {
            Path file = s.file();
            Path dir = a.has("dir") ? Path.of(a.get("dir")) : file.toAbsolutePath().getParent();
            Files.createDirectories(dir);
            String base = file.getFileName().toString().replaceFirst("(?i)\\.pdf$", "");
            List<Path> parts;
            int modes = (a.has("every") ? 1 : 0) + (a.has("at") ? 1 : 0) + (a.flag("bookmarks") ? 1 : 0);
            if (modes > 1) {
                throw new IllegalArgumentException("use only one of --every, --at and --bookmarks");
            }
            if (a.has("every")) {
                int n = a.number("every");
                parts = on(s, x -> PageService.split(x, n, dir, base));
            } else if (a.has("at")) {
                List<Integer> at = PageService.parseRanges(a.get("at"), s.pageCount());
                parts = on(s, x -> PageService.splitAt(x, at, dir, base));
            } else if (a.flag("bookmarks")) {
                parts = on(s, x -> PageService.splitAt(x, PageService.topLevelBookmarkPages(x), dir, base));
            } else {
                throw new IllegalArgumentException("split needs --every N, --at PAGES or --bookmarks");
            }
            out.println("Wrote " + parts.size() + " files to " + dir);
        }
    }

    private void rotate(Args a) throws Exception {
        modify(a, "rotated", s -> {
            List<Integer> pages = a.has("pages") ? PageService.parseRanges(a.get("pages"), s.pageCount())
                    : allPages(s.pageCount());
            int deg = a.has("degrees") ? a.number("degrees") : 90;
            if (deg % 90 != 0) {
                throw new IllegalArgumentException("--degrees must be a multiple of 90");
            }
            s.undoManager().execute(s, PageService.rotate(pages, deg));
        });
    }

    private void delete(Args a) throws Exception {
        modify(a, "deleted", s -> s.undoManager().execute(s,
                PageService.delete(PageService.parseRanges(a.require("pages"), s.pageCount()))));
    }

    private void protect(Args a) throws Exception {
        String owner = a.require("owner");
        modify(a, "protected", s -> SecurityService.protect(s, new SecurityService.Protection(a.get("user", ""), owner,
                !a.flag("no-print"), !a.flag("no-copy"), !a.flag("no-modify"), !a.flag("no-modify"), true,
                !a.flag("no-modify"))));
    }

    private void decrypt(Args a) throws Exception {
        a.require("password");
        modify(a, "decrypted", SecurityService::removeSecurity);
    }

    private void sanitize(Args a) throws Exception {
        modify(a, "sanitized", s -> {
            SanitizeService.Report r = SanitizeService.sanitize(s, new SanitizeService.Options(true, true, true,
                    a.flag("comments"), a.flag("bookmarks")));
            out.println("Removed " + r.scripts() + " script(s), " + r.attachments() + " attachment(s), "
                    + r.comments() + " comment(s)");
        });
    }

    // ------------------------------------------------------------------ helpers

    @FunctionalInterface
    private interface Change {
        void apply(PdfSession s) throws Exception;
    }

    private void modify(Args a, String suffix, Change change) throws Exception {
        try (PdfSession s = open(a)) {
            Path src = s.file();
            Path target = a.has("out") ? Path.of(a.get("out")).toAbsolutePath()
                    : src.resolveSibling(src.getFileName().toString().replaceFirst("(?i)\\.pdf$", "") + "-" + suffix
                    + ".pdf");
            on(s, x -> {
                change.apply(x);
                x.save(target, false);
                return null;
            });
            out.println("Wrote " + target);
        }
    }

    private static List<Integer> allPages(int n) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(i);
        }
        return l;
    }

    private static void requireFile(Path p) {
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException("File not found: " + p);
        }
    }

    private PdfSession open(Args a) throws Exception {
        if (a.positional.isEmpty()) {
            throw new IllegalArgumentException(a.command + " needs an input file");
        }
        Path p = Path.of(a.positional.get(0));
        requireFile(p);
        return PdfSession.open(p, a.get("password", ""));
    }

    private static <T> T on(PdfSession s, PdfSession.DocTask<T> task) throws Exception {
        return s.submit(Priority.EDIT, task).get(30, TimeUnit.MINUTES);
    }

    /** Minimal parser: positionals plus --key value and --flag. */
    static final class Args {
        final String command;
        final List<String> positional = new ArrayList<>();
        final Map<String, String> options = new java.util.HashMap<>();
        private static final java.util.Set<String> FLAGS = java.util.Set.of("no-bookmarks", "bookmarks", "no-print",
                "no-copy", "no-modify", "comments");

        private Args(String command) {
            this.command = command;
        }

        static Args parse(String[] argv) {
            Args a = new Args(argv[0]);
            for (int i = 1; i < argv.length; i++) {
                String s = argv[i];
                if (s.startsWith("--")) {
                    String key = s.substring(2);
                    if (FLAGS.contains(key)) {
                        a.options.put(key, "true");
                    } else {
                        if (i + 1 >= argv.length) {
                            throw new IllegalArgumentException("Missing value for " + s);
                        }
                        a.options.put(key, argv[++i]);
                    }
                } else {
                    a.positional.add(s);
                }
            }
            return a;
        }

        boolean has(String k) {
            return options.containsKey(k);
        }

        boolean flag(String k) {
            return "true".equals(options.get(k));
        }

        String get(String k) {
            return options.get(k);
        }

        String get(String k, String def) {
            return options.getOrDefault(k, def);
        }

        int number(String k) {
            try {
                return Integer.parseInt(options.get(k).strip());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("--" + k + " must be a whole number, not '" + options.get(k) + "'");
            }
        }

        /** Options each command accepts; a typo such as --page must not be silently ignored. */
        private static final Map<String, java.util.Set<String>> VALID = Map.ofEntries(
                Map.entry("info", java.util.Set.of("password")),
                Map.entry("text", java.util.Set.of("password", "pages", "out")),
                Map.entry("combine", java.util.Set.of("password", "no-bookmarks")),
                Map.entry("extract", java.util.Set.of("password", "pages", "out")),
                Map.entry("split", java.util.Set.of("password", "every", "at", "bookmarks", "dir")),
                Map.entry("rotate", java.util.Set.of("password", "pages", "degrees", "out")),
                Map.entry("delete", java.util.Set.of("password", "pages", "out")),
                Map.entry("protect", java.util.Set.of("password", "owner", "user", "no-print", "no-copy",
                        "no-modify", "out")),
                Map.entry("decrypt", java.util.Set.of("password", "out")),
                Map.entry("sanitize", java.util.Set.of("password", "comments", "bookmarks", "out")),
                Map.entry("samples", java.util.Set.of()));

        void checkOptions() {
            java.util.Set<String> ok = VALID.get(command);
            if (ok == null) {
                return; // unknown command: reported later with the usage text
            }
            for (String k : options.keySet()) {
                if (!ok.contains(k)) {
                    throw new IllegalArgumentException("Unknown option --" + k + " for " + command);
                }
            }
        }

        String require(String k) {
            String v = options.get(k);
            if (v == null) {
                throw new IllegalArgumentException(command + " needs --" + k);
            }
            return v;
        }
    }
}
