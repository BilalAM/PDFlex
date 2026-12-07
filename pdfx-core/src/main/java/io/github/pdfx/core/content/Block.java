package io.github.pdfx.core.content;

import io.github.pdfx.core.geom.Box;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A piece of page content created with PDFx (text, shape or image). It is written as ordinary PDF content
 * wrapped in a marked-content sequence ({@code /PDFxBlock <</Data (...)>> BDC ... EMC}) that keeps its
 * source, so PDFx can edit it again as a unit; other viewers simply show the content.
 *
 * <p>Geometry: for text and images (x, y) is the top-left corner as the page is displayed, in PDF user
 * space, and width/height are measured in display orientation; {@code rotation} is the page rotation the
 * block was laid out for (its content is drawn upright on screen). Shapes use a PDF-space box.
 *
 * @param id     stable identifier within the page
 * @param height text: computed by layout; shapes and images: as given
 */
public record Block(String id, Kind kind, double x, double y, double width, double height, int rotation,
                    List<Paragraph> paragraphs, Shape shape, String imageName, double angle) {

    public enum Kind { TEXT, SHAPE, IMAGE }

    /**
     * A line, arrow, rectangle or ellipse. Lines go from (x1, y1) to (x2, y2) in PDF space; boxes use the
     * block's x, y, width, height (PDF space, y = top).
     */
    public record Shape(Type type, double x1, double y1, double x2, double y2, float[] stroke, float[] fill,
                        double lineWidth, boolean dashed, double opacity) {
        public enum Type { LINE, ARROW, RECTANGLE, ELLIPSE }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type.name());
            m.put("pts", List.of(x1, y1, x2, y2));
            m.put("stroke", stroke == null ? null : List.of(stroke[0], stroke[1], stroke[2]));
            m.put("fill", fill == null ? null : List.of(fill[0], fill[1], fill[2]));
            m.put("lw", lineWidth);
            m.put("dash", dashed);
            m.put("alpha", opacity);
            return m;
        }

        @SuppressWarnings("unchecked")
        static Shape fromMap(Map<String, Object> m) {
            List<Object> p = (List<Object>) m.get("pts");
            return new Shape(Type.valueOf((String) m.get("type")), TextStyle.num(p.get(0)), TextStyle.num(p.get(1)),
                    TextStyle.num(p.get(2)), TextStyle.num(p.get(3)), color(m.get("stroke")), color(m.get("fill")),
                    TextStyle.num(m.getOrDefault("lw", 1)), Boolean.TRUE.equals(m.get("dash")),
                    TextStyle.num(m.getOrDefault("alpha", 1)));
        }

        public Shape withStroke(float[] c) {
            return new Shape(type, x1, y1, x2, y2, c, fill, lineWidth, dashed, opacity);
        }

        public Shape withFill(float[] c) {
            return new Shape(type, x1, y1, x2, y2, stroke, c, lineWidth, dashed, opacity);
        }

        public Shape withLineWidth(double w) {
            return new Shape(type, x1, y1, x2, y2, stroke, fill, w, dashed, opacity);
        }

        public Shape translate(double dx, double dy) {
            return new Shape(type, x1 + dx, y1 + dy, x2 + dx, y2 + dy, stroke, fill, lineWidth, dashed, opacity);
        }
    }

    @SuppressWarnings("unchecked")
    private static float[] color(Object o) {
        if (!(o instanceof List<?> l) || l.size() < 3) {
            return null;
        }
        return new float[] {TextStyle.num(l.get(0)), TextStyle.num(l.get(1)), TextStyle.num(l.get(2))};
    }

    public Block {
        paragraphs = paragraphs == null ? List.of() : List.copyOf(paragraphs);
        rotation = ((rotation % 360) + 360) % 360;
        angle = ((angle % 360) + 540) % 360 - 180; // -180..180
    }

    /** A block that is not turned (angle 0). */
    public Block(String id, Kind kind, double x, double y, double width, double height, int rotation,
                 List<Paragraph> paragraphs, Shape shape, String imageName) {
        this(id, kind, x, y, width, height, rotation, paragraphs, shape, imageName, 0);
    }

    /** Turned by {@code degrees} counter-clockwise (as displayed) about its centre. */
    public Block withAngle(double degrees) {
        return new Block(id, kind, x, y, width, height, rotation, paragraphs, shape, imageName, degrees);
    }

    public static Block text(String id, double x, double y, double width, int rotation, List<Paragraph> ps) {
        return new Block(id, Kind.TEXT, x, y, width, 0, rotation, ps, null, null);
    }

    public static Block shape(String id, Shape s) {
        double x = Math.min(s.x1(), s.x2());
        double top = Math.max(s.y1(), s.y2());
        return new Block(id, Kind.SHAPE, x, top, Math.abs(s.x2() - s.x1()), Math.abs(s.y2() - s.y1()), 0, List.of(),
                s, null);
    }

    public static Block image(String id, double x, double y, double width, double height, int rotation,
                              String imageName) {
        return new Block(id, Kind.IMAGE, x, y, width, height, rotation, List.of(), null, imageName);
    }

    public Block withParagraphs(List<Paragraph> ps) {
        return new Block(id, kind, x, y, width, height, rotation, ps, shape, imageName, angle);
    }

    public Block withHeight(double h) {
        return new Block(id, kind, x, y, width, h, rotation, paragraphs, shape, imageName, angle);
    }

    public Block withWidth(double w) {
        return new Block(id, kind, x, y, Math.max(8, w), height, rotation, paragraphs, shape, imageName, angle);
    }

    public Block withSize(double w, double h) {
        return new Block(id, kind, x, y, Math.max(4, w), Math.max(4, h), rotation, paragraphs, shape, imageName,
                angle);
    }

    public Block withShape(Shape s) {
        return kind == Kind.SHAPE ? shape(id, s).withAngle(angle) : this;
    }

    public Block withId(String newId) {
        return new Block(newId, kind, x, y, width, height, rotation, paragraphs, shape, imageName, angle);
    }

    /** Moves the block by (dx, dy) in PDF space. */
    public Block translate(double dx, double dy) {
        if (kind == Kind.SHAPE) {
            return shape(id, shape.translate(dx, dy)).withAngle(angle);
        }
        return new Block(id, kind, x + dx, y + dy, width, height, rotation, paragraphs, shape, imageName, angle);
    }

    /** The plain text (paragraphs separated by newlines). */
    public String plainText() {
        List<String> l = new ArrayList<>();
        for (Paragraph p : paragraphs) {
            l.add(p.text());
        }
        return String.join("\n", l);
    }

    /** The PDF-space rectangle covered by the block (around the turned block if it has an angle). */
    public Box bounds() {
        Box b = baseBounds();
        if (Math.abs(angle) < 1e-9) {
            return b;
        }
        double[] c = corners();
        return new Box(Math.min(Math.min(c[0], c[2]), Math.min(c[4], c[6])),
                Math.min(Math.min(c[1], c[3]), Math.min(c[5], c[7])),
                Math.max(Math.max(c[0], c[2]), Math.max(c[4], c[6])),
                Math.max(Math.max(c[1], c[3]), Math.max(c[5], c[7])));
    }

    /** The four corners (x, y pairs) of the turned block in PDF space. */
    public double[] corners() {
        Box b = baseBounds();
        double cx = (b.x1() + b.x2()) / 2;
        double cy = (b.y1() + b.y2()) / 2;
        double a = Math.toRadians(angle);
        double cos = Math.cos(a);
        double sin = Math.sin(a);
        double[] pts = {b.x1(), b.y1(), b.x2(), b.y1(), b.x2(), b.y2(), b.x1(), b.y2()};
        for (int i = 0; i < 8; i += 2) {
            double dx = pts[i] - cx;
            double dy = pts[i + 1] - cy;
            pts[i] = cx + dx * cos - dy * sin;
            pts[i + 1] = cy + dx * sin + dy * cos;
        }
        return pts;
    }

    /** The rectangle of the block before it is turned. */
    public Box baseBounds() {
        if (kind == Kind.SHAPE && (shape.type() == Shape.Type.LINE || shape.type() == Shape.Type.ARROW)) {
            double pad = Math.max(2, shape.lineWidth() * 3);
            return new Box(Math.min(shape.x1(), shape.x2()) - pad, Math.min(shape.y1(), shape.y2()) - pad,
                    Math.max(shape.x1(), shape.x2()) + pad, Math.max(shape.y1(), shape.y2()) + pad);
        }
        if (kind == Kind.SHAPE) {
            return new Box(x, y - height, x + width, y);
        }
        return BlockGeometry.displayBox(rotation, x, y, width, height);
    }

    String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", 1);
        m.put("id", id);
        m.put("kind", kind.name());
        m.put("box", List.of(x, y, width, height));
        m.put("rot", rotation);
        if (!paragraphs.isEmpty()) {
            List<Object> ps = new ArrayList<>();
            for (Paragraph p : paragraphs) {
                ps.add(p.toMap());
            }
            m.put("paras", ps);
        }
        if (shape != null) {
            m.put("shape", shape.toMap());
        }
        if (imageName != null) {
            m.put("img", imageName);
        }
        if (Math.abs(angle) > 1e-9) {
            m.put("angle", angle);
        }
        return Json.write(m);
    }

    @SuppressWarnings("unchecked")
    static Block fromJson(String json) {
        Map<String, Object> m = (Map<String, Object>) Json.parse(json);
        List<Object> box = (List<Object>) m.get("box");
        List<Paragraph> ps = new ArrayList<>();
        for (Object o : (List<Object>) m.getOrDefault("paras", List.of())) {
            ps.add(Paragraph.fromMap((Map<String, Object>) o));
        }
        Shape shape = m.get("shape") instanceof Map<?, ?> sm ? Shape.fromMap((Map<String, Object>) sm) : null;
        return new Block((String) m.get("id"), Kind.valueOf((String) m.get("kind")), TextStyle.num(box.get(0)),
                TextStyle.num(box.get(1)), TextStyle.num(box.get(2)), TextStyle.num(box.get(3)),
                (int) TextStyle.num(m.getOrDefault("rot", 0)), ps, shape, (String) m.get("img"),
                TextStyle.num(m.getOrDefault("angle", 0)));
    }
}
