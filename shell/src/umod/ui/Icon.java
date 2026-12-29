package umod.ui;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

import java.util.HashMap;
import java.util.Map;

/** Line icons on a 24-unit grid: M/L/Q/Z as in SVG, "O x y r" for a circle. */
public final class Icon {
    private static final Map<String, Path> ALL = new HashMap<>();
    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);

    static {
        P.setStrokeWidth(2);
        P.setStrokeCap(Paint.Cap.ROUND);
        P.setStrokeJoin(Paint.Join.ROUND);
        add("play", "M 8 5 L 19 12 L 8 19 Z");
        add("stop", "M 7 7 L 17 7 L 17 17 L 7 17 Z");
        add("back", "M 15 5 L 8 12 L 15 19");
        add("search", "O 10.5 10.5 6 M 15 15 L 20 20");
        add("random", "M 3 7 L 7 7 L 15 17 L 20 17 M 17 14 L 20 17 L 17 20 M 3 17 L 7 17 L 9.5 14 M 12.5 10 L 15 7 L 20 7 M 17 4 L 20 7 L 17 10");
        ALL.put("gear", gear());
        add("skins", "M 5 4 L 11 4 L 11 13 L 5 13 Z M 13 11 L 19 11 L 19 20 L 13 20 Z M 13 4 L 19 4 L 19 7 L 13 7 Z M 5 17 L 11 17 L 11 20 L 5 20 Z");
        add("exit", "M 13 4 L 5 4 L 5 20 L 13 20 M 10 12 L 20 12 M 16 8 L 20 12 L 16 16");
        add("heart", "M 12 20 Q 3 14 3.5 9 Q 4 4.5 8 4.5 Q 10.8 4.5 12 7.5 Q 13.2 4.5 16 4.5 Q 20 4.5 20.5 9 Q 21 14 12 20 Z");
        add("sort", "M 4 7 L 20 7 M 4 12 L 15 12 M 4 17 L 10 17");
        add("pause", "M 8.5 5 L 8.5 19 M 15.5 5 L 15.5 19");
        add("retry", "M 19.5 12 Q 19.5 19.5 12 19.5 Q 4.5 19.5 4.5 12 Q 4.5 4.5 12 4.5 Q 16.5 4.5 18.7 8 M 19.3 3.5 L 18.8 8.2 L 14.2 7.8");
        add("copy", "M 9 9 L 20 9 L 20 20 L 9 20 Z M 6 15 L 4 15 L 4 4 L 15 4 L 15 6");
        add("edit", "M 4 20 L 5 15.5 L 16 4.5 L 19.5 8 L 8.5 19 Z M 13.5 7 L 17 10.5");
        add("trash", "M 4 7 L 20 7 M 9 7 L 9 4 L 15 4 L 15 7 M 6 7 L 7 20 L 17 20 L 18 7");
        add("export", "M 12 15 L 12 4 M 7.5 8 L 12 3.8 L 16.5 8 M 4 14 L 4 20 L 20 20 L 20 14");
        add("import", "M 12 4 L 12 15 M 7.5 11 L 12 15.2 L 16.5 11 M 4 14 L 4 20 L 20 20 L 20 14");
        add("undo", "M 8 5 L 4 9 L 8 13 M 4.5 9 L 14 9 Q 20 9 20 14 Q 20 19 14 19 L 9 19");
        add("redo", "M 16 5 L 20 9 L 16 13 M 19.5 9 L 10 9 Q 4 9 4 14 Q 4 19 10 19 L 15 19");
        add("close", "M 6 6 L 18 18 M 18 6 L 6 18");
        add("check", "M 5 12.5 L 10 17.5 L 19.5 7");
        add("volume", "M 4 9.5 L 8 9.5 L 13 5 L 13 19 L 8 14.5 L 4 14.5 Z M 16.5 8.5 Q 19 12 16.5 15.5 M 19 6 Q 23 12 19 18");
        add("screen", "M 7 3 L 17 3 L 17 21 L 7 21 Z M 11 18 L 13 18");
        add("tiles", "M 4 4 L 20 4 L 20 20 L 4 20 Z M 12 4 L 12 20 M 4 12 L 20 12");
        add("data", "M 5 20 L 5 13 M 12 20 L 12 5 M 19 20 L 19 9");
        add("info", "O 12 12 8.5 M 12 11 L 12 16 M 12 7.8 L 12 8");
        add("rename", "M 5 6 L 5 4.5 L 17 4.5 L 17 6 M 11 4.5 L 11 19 M 8.5 19 L 13.5 19 M 20 10 L 20 19");
        add("image", "M 4 5 L 20 5 L 20 19 L 4 19 Z M 4 16 L 9.5 11 L 13.5 15 L 16 12.5 L 20 16 O 15.5 8.8 1.2");
        add("plus", "M 12 5 L 12 19 M 5 12 L 19 12");
    }

    private Icon() {}

    private static void add(String name, String d) {
        Path p = new Path();
        String[] t = d.split(" ");
        for (int i = 0; i < t.length; ) {
            switch (t[i++]) {
                case "M": p.moveTo(f(t[i++]), f(t[i++])); break;
                case "L": p.lineTo(f(t[i++]), f(t[i++])); break;
                case "Q": p.quadTo(f(t[i++]), f(t[i++]), f(t[i++]), f(t[i++])); break;
                case "O": p.addCircle(f(t[i++]), f(t[i++]), f(t[i++]), Path.Direction.CW); break;
                default: p.close();
            }
        }
        ALL.put(name, p);
    }

    private static Path gear() {
        Path p = new Path();
        for (int i = 0; i < 32; i++) {
            float r = i % 4 < 2 ? 9.6f : 7;
            double a = (i + (i % 2 == 0 ? 0.25 : -0.25)) * Math.PI / 16;
            float x = 12 + r * (float) Math.cos(a), y = 12 + r * (float) Math.sin(a);
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.close();
        p.addCircle(12, 12, 3, Path.Direction.CW);
        return p;
    }

    private static float f(String s) { return Float.parseFloat(s); }

    /** Draws the icon in a size-by-size box around (cx, cy). */
    public static void draw(Canvas c, String name, float cx, float cy, float size, int color, boolean filled) {
        P.setColor(color);
        P.setStyle(filled ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
        c.save();
        c.translate(cx - size / 2, cy - size / 2);
        c.scale(size / 24, size / 24);
        c.drawPath(ALL.get(name), P);
        c.restore();
    }
}
