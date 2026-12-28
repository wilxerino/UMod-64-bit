package umod.skin;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

import java.io.File;

/** Draws a skin's board pieces. The editor preview and the compiler share it, so what you edit is what you play. */
public final class BoardArt {
    static final String ORIGINAL_BOARD = "res/UI/Prop/loop1_bg_1.jpg";
    /** The game's first background, for previews of the original look; set by SkinStore. */
    static Bitmap originalBoard;

    private final Skin skin;
    private final Bitmap tileImage, boardImage;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final Rect src = new Rect(), dst = new Rect();
    private final Path clip = new Path();
    private final int tile, tile2, head, holdBody, mark, holdOn, board, board2, hit, miss, line, bonus;
    private final float radius, gap, border, dim, lineWidth;
    private final boolean effects;
    private Shader tileShade, glossShade, headShade, boardShade;
    private float shadeH, headH, boardH;

    public BoardArt(Skin s) {
        skin = s;
        tileImage = load(s.image("tileImage"), 512);
        Bitmap b = s.original() ? originalBoard : load(s.image("boardImage"), 960);
        boardImage = b != null && s.num("boardBlur") > 0 ? blur(b, s.num("boardBlur")) : b;
        tile = s.color("tile");
        tile2 = s.flag("tileGrad") ? s.color("tile2") : tile;
        head = s.color("holdHead");
        holdBody = s.color("holdBody");
        mark = s.color("holdMark");
        holdOn = s.color("holdOn");
        board = s.color("board");
        board2 = s.flag("boardGrad") ? s.color("board2") : board;
        hit = s.color("hit");
        miss = s.color("miss");
        line = s.color("line");
        bonus = s.flag("holdCount") ? s.color("holdLabel") : 0;
        radius = s.num("tileRadius");
        gap = s.num("tileGap");
        border = s.num("tileBorder");
        dim = s.num("boardDim");
        lineWidth = s.num("lineWidth");
        effects = s.flag("effects");
        edge.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        gloss.setAlpha(Math.round(110 * s.num("tileGloss")));
    }

    public Skin skin() { return skin; }

    /** Average colour behind the HUD, for picking readable ink. */
    public int backdrop() {
        if (boardImage == null) return board;
        Bitmap one = Bitmap.createScaledBitmap(boardImage, 1, 1, true);
        return umod.ui.Ui.mix(one.getPixel(0, 0), 0xff000000, dim);
    }

    public void board(Canvas c, float w, float h) {
        if (boardImage != null) {
            float k = Math.max(w / boardImage.getWidth(), h / boardImage.getHeight());
            int sw = Math.round(w / k), sh = Math.round(h / k);
            src.set((boardImage.getWidth() - sw) / 2, (boardImage.getHeight() - sh) / 2, (boardImage.getWidth() + sw) / 2, (boardImage.getHeight() + sh) / 2);
            dst.set(0, 0, Math.round(w), Math.round(h));
            fill.setShader(null);
            fill.setColor(0xff000000);
            c.drawBitmap(boardImage, src, dst, fill);
            fill.setAlpha(Math.round(dim * 255));
            c.drawRect(0, 0, w, h, fill);
            return;
        }
        if (boardShade == null || boardH != h) boardShade = down(boardH = h, board, board2);
        solid(boardShade);
        c.drawRect(0, 0, w, h, fill);
    }

    public void lines(Canvas c, float w, float h, float dp) {
        if (lineWidth == 0) return;
        plain(line);
        float half = lineWidth * dp / 2;
        for (int i = 1; i < 4; i++) c.drawRect(w * i / 4 - half, 0, w * i / 4 + half, h, fill);
    }

    /** The points a finished hold brought. */
    public void bonus(Canvas c, int n, float x, float y, float size) {
        if (bonus == 0) return;
        text.setColor(bonus);
        text.setTextSize(size);
        c.drawText("+" + n, x, y, text);
    }

    /** One tile filling the given cell, minus the skin's gap. */
    public void tile(Canvas c, float l, float t, float r, float b) {
        float w = inset(l, t, r, b), h = box.height(), rad = radius * w;
        if (tileShade == null || shadeH != h) {
            shadeH = h;
            tileShade = down(h, tile, tile2);
            glossShade = new LinearGradient(0, 0, 0, h * 0.55f, 0xffffffff, 0x10ffffff, Shader.TileMode.CLAMP);
        }
        c.save();
        c.translate(box.left, box.top);
        box.offsetTo(0, 0);
        if (tileImage != null) {
            clip.rewind();
            clip.addRoundRect(box, rad, rad, Path.Direction.CW);
            c.clipPath(clip);
            fill.setShader(null);
            fill.setColor(0xff000000);
            cover(tileImage, w, h);
            c.drawBitmap(tileImage, src, box, fill);
        } else {
            solid(tileShade);
            c.drawRoundRect(box, rad, rad, fill);
        }
        if (gloss.getAlpha() > 0) {
            float m = w * 0.05f;
            gloss.setShader(glossShade);
            box.set(m, m, w - m, h * 0.55f);
            c.drawRoundRect(box, Math.max(0, rad - m), Math.max(0, rad - m), gloss);
        }
        border(c, w, h, rad);
        c.restore();
    }

    /** Border of a tile whose box starts at 0,0. */
    private void border(Canvas c, float w, float h, float rad) {
        if (border == 0) return;
        float s = border * w;
        edge.setColor(skin.color("tileEdge"));
        edge.setStrokeWidth(s);
        box.set(s / 2, s / 2, w - s / 2, h - s / 2);
        c.drawRoundRect(box, Math.max(0, rad - s / 2), Math.max(0, rad - s / 2), edge);
    }

    /** A hold: body up to t, head of height tileH at the bottom. held 0..1 fills it from the bottom. */
    public void hold(Canvas c, float l, float t, float r, float b, float tileH, float held) {
        float w = inset(l, t, r, b), rad = radius * w;
        plain(holdBody);
        c.drawRoundRect(box, rad, rad, fill);
        head(c, box.left, box.bottom, w, Math.min(box.height(), tileH * 1.35f), box.height());
        if (held > 0) {
            float top = box.bottom - box.height() * held;
            c.save();
            c.clipRect(box.left, top, box.right, box.bottom);
            plain(holdOn);
            c.drawRoundRect(box, rad, rad, fill);
            c.restore();
        }
        c.save();
        c.translate(box.left, box.top);
        border(c, w, box.height(), rad);
        c.restore();
    }

    /** Hold head standing on (l, bottom): solid at the foot, fading into the body, with guide line and ring. */
    void head(Canvas c, float l, float bottom, float w, float h, float full) {
        float rad = radius * w;
        if (headShade == null || headH != h) {
            headH = h;
            headShade = new LinearGradient(0, 0, 0, h, new int[]{head & 0xffffff, head, head}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP);
        }
        c.save();
        c.translate(l, bottom - h);
        solid(headShade);
        box.set(0, -rad * 2, w, h);
        c.save();
        c.clipRect(0, 0, w, h);
        c.drawRoundRect(box, rad, rad, fill);
        c.restore();
        plain(mark);
        float cy = h * 0.66f, ring = w * 0.13f, thick = Math.max(1, w * 0.028f);
        fill.setAlpha(150);
        c.drawRect(w / 2 - thick / 2, Math.min(cy - ring, h - full + w * 0.2f), w / 2 + thick / 2, cy - ring, fill);
        edge.setColor(mark);
        edge.setStrokeWidth(thick);
        c.drawCircle(w / 2, cy, ring, edge);
        c.restore();
        box.set(l, bottom - full, l + w, bottom);
    }

    /** What is left of a tile that was hit, p from 0 to 1. */
    public void hit(Canvas c, float l, float t, float r, float b, float p) {
        float w = inset(l, t, r, b), rad = radius * w, k = 1 - p;
        plain(tile);
        fill.setAlpha(Math.round(50 * k + 14));
        c.drawRoundRect(box, rad, rad, fill);
        if (!effects) return;
        float s = w * 0.08f * k, grow = w * 0.35f * p;
        edge.setColor(hit);
        edge.setAlpha(Math.round(255 * k));
        edge.setStrokeWidth(s);
        box.inset(-grow * 0.4f, -grow * 0.4f);
        c.drawRoundRect(box, rad + grow * 0.4f, rad + grow * 0.4f, edge);
        plain(hit);
        fill.setAlpha(Math.round(130 * k * k));
        c.drawCircle((l + r) / 2, (t + b) / 2, w * (0.2f + 0.5f * p), fill);
    }

    public void miss(Canvas c, float l, float t, float r, float b) {
        float w = inset(l, t, r, b);
        plain(miss);
        c.drawRoundRect(box, radius * w, radius * w, fill);
    }

    /**
     * Frame-sized pieces for the compiler. The engine stretches a hold's body to its length, so its corners are
     * drawn flatter. edgeTop and edgeBottom are the border's thickness there, relative to the sides; below 0 leaves
     * that end open, and edgeTop NaN means no border at all.
     */
    void body(Canvas c, float w, float h, int color, boolean roundTop, float edgeTop, float edgeBottom) {
        float l = gap * w / 2, rad = radius * (w - 2 * l), top = roundTop ? Math.min(rad / 2, w * 0.16f) : 0; // the fill below its cap starts at 0.16
        clip.rewind();
        box.set(l, l / 2, w - l, h - l / 2);
        clip.addRoundRect(box, new float[]{rad * (roundTop ? 1 : 0), top, rad * (roundTop ? 1 : 0), top, rad, rad / 2, rad, rad / 2}, Path.Direction.CW);
        plain(color);
        c.drawPath(clip, fill);
        if (border == 0 || Float.isNaN(edgeTop)) return;
        float s = border * (w - 2 * l), in = Math.max(0, rad - s), inTop = Math.max(0, top - s * Math.max(0, edgeTop));
        box.set(l + s, edgeTop < 0 ? -h : box.top + s * edgeTop, w - l - s, edgeBottom < 0 ? h * 2 : box.bottom - s * edgeBottom);
        c.save();
        c.clipPath(clip);
        clip.addRoundRect(box, new float[]{roundTop ? in : 0, inTop, roundTop ? in : 0, inTop, in, in / 2, in, in / 2}, Path.Direction.CW);
        clip.setFillType(Path.FillType.EVEN_ODD);
        plain(skin.color("tileEdge"));
        c.drawPath(clip, fill);
        clip.setFillType(Path.FillType.WINDING);
        c.restore();
    }

    void body(Canvas c, float w, float h, int color) { body(c, w, h, color, true, Float.NaN, 0); }

    void headFrame(Canvas c, float w, float h) {
        float l = gap * w / 2;
        float full = w - 2 * l, s = border * full, rad = radius * full;
        head(c, l, h - l, full, h - l, h - l);
        if (border == 0) return;
        c.save();
        c.clipRect(0, h * 0.12f, w, h); // above it the body shows through, border and all
        edge.setColor(skin.color("tileEdge"));
        edge.setStrokeWidth(s);
        box.set(l + s / 2, -h, w - l - s / 2, h - l - s / 2);
        c.drawRoundRect(box, Math.max(0, rad - s / 2), Math.max(0, rad - s / 2), edge);
        c.restore();
    }

    /** Sets box to the cell minus the gap and returns its width. */
    private float inset(float l, float t, float r, float b) {
        float g = gap * (r - l) / 2;
        box.set(l + g, t + g, r - g, b - g);
        return box.width();
    }

    private void solid(Shader s) { fill.setColor(0xff000000); fill.setShader(s); }
    private void plain(int color) { fill.setShader(null); fill.setColor(color); }

    private static Shader down(float h, int a, int b) { return new LinearGradient(0, 0, 0, h, a, b, Shader.TileMode.CLAMP); }

    private void cover(Bitmap b, float w, float h) {
        float k = Math.max(w / b.getWidth(), h / b.getHeight());
        int sw = Math.round(w / k), sh = Math.round(h / k), x = (b.getWidth() - sw) / 2, y = (b.getHeight() - sh) / 2;
        src.set(x, y, x + sw, y + sh);
    }

    static Bitmap load(File f, int max) {
        if (f == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > max * 2) o.inSampleSize *= 2;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    /** Three box passes on a reduced copy; strength 0..1. */
    private static Bitmap blur(Bitmap in, float strength) {
        int w = 180, h = Math.max(1, in.getHeight() * w / in.getWidth()), rad = 1 + Math.round(strength * 13);
        int[] a = new int[w * h], b = new int[w * h];
        Bitmap.createScaledBitmap(in, w, h, true).getPixels(a, 0, w, 0, 0, w, h);
        for (int i = 0; i < 3; i++) {
            pass(a, b, w, h, 1, w, rad);
            pass(b, a, h, w, w, 1, rad);
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Blurs n lines of len pixels; step moves along a line, stride to the next one. */
    private static void pass(int[] in, int[] out, int len, int n, int step, int stride, int rad) {
        int k = rad * 2 + 1;
        for (int y = 0; y < n; y++) {
            int o = y * stride, r = 0, g = 0, b = 0;
            for (int i = -rad; i <= rad; i++) {
                int p = in[o + Math.max(0, Math.min(len - 1, i)) * step];
                r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255;
            }
            for (int x = 0; x < len; x++) {
                out[o + x * step] = 0xff000000 | r / k << 16 | g / k << 8 | b / k;
                int p = in[o + Math.min(len - 1, x + rad + 1) * step], q = in[o + Math.max(0, x - rad) * step];
                r += (p >> 16 & 255) - (q >> 16 & 255); g += (p >> 8 & 255) - (q >> 8 & 255); b += (p & 255) - (q & 255);
            }
        }
    }
}
