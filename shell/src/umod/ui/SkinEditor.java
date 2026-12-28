package umod.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;

import umod.app.Shell;
import umod.skin.BoardArt;
import umod.skin.Skin;

/** Edits a user skin on a live board. Every change shows at once, is saved shortly after, and can be undone. */
public final class SkinEditor extends Screen {
    private static final String[] TABS = {"Tiles", "Holds", "Board", "Effects", "Interface", "HUD"};
    private static final int UNDO = 100;

    private final Deque<String> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final BoardPreview board;
    private final HudView hud;
    private final HudHandle handle;
    private final FrameLayout stage, bottom;
    private final Btn[] tabs = new Btn[TABS.length];
    private final Btn back, forward;
    private final HorizontalScrollView strip;
    private Skin skin;
    private String tab, element = "score";
    private boolean gesture;
    private final Runnable commit = new Runnable() { @Override public void run() { commit(); } };

    public SkinEditor(final Shell shell, Skin s, String tab) {
        super(shell);
        skin = s;
        this.tab = tab;
        Context c = getContext();
        LinearLayout page = new LinearLayout(c);
        page.setOrientation(LinearLayout.VERTICAL);
        addView(page, new LayoutParams(-1, -1));

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(new Btn(c, Btn.BARE, "back", null, "Back", new Runnable() { @Override public void run() { shell.back(); } }), Ui.line(48, 48, 0, 8, 0, 4, 0));
        Label name = new Label(c, s.name(), 22, Label.TITLE);
        name.setMaxLines(1);
        bar.addView(name, Ui.line(0, -2, 1, 0, 0, 0, 0));
        back = new Btn(c, Btn.BARE, "undo", null, "Undo", new Runnable() { @Override public void run() { step(undo, redo); } });
        forward = new Btn(c, Btn.BARE, "redo", null, "Redo", new Runnable() { @Override public void run() { step(redo, undo); } });
        bar.addView(back, Ui.line(52, 48, 0, 0, 0, 0, 0));
        bar.addView(forward, Ui.line(52, 48, 0, 0, 0, 8, 0));
        page.addView(bar, Ui.line(-1, 48, 0, 0, 6, 0, 8));

        stage = new FrameLayout(c) {
            /** Keeps the board in the proportions of the screen, so HUD positions mean what they will in play. */
            @Override protected void onMeasure(int ws, int hs) {
                int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
                float ratio = shell.root.getWidth() / (float) Math.max(1, shell.root.getHeight());
                int bw = Math.min(w, Math.round(h * ratio));
                setMeasuredDimension(w, h);
                for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(bw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                hud.unit(Ui.D * bw / Math.max(1, shell.root.getWidth()));
                int top = Math.round(shell.insetTop() * h / (float) Math.max(1, shell.root.getHeight()));
                hud.setPadding(0, top, 0, 0);
            }
        };
        board = new BoardPreview(c);
        hud = new HudView(c, true);
        handle = new HudHandle(c);
        stage.addView(board, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
        stage.addView(hud, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
        stage.addView(handle, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
        page.addView(stage, Ui.line(-1, 0, 1, 0, 0, 0, 0));

        strip = new HorizontalScrollView(c);
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout in = new LinearLayout(c);
        in.setPadding(Ui.px(8), 0, Ui.px(8), 0);
        for (int i = 0; i < TABS.length; i++) {
            final String t = TABS[i];
            tabs[i] = new Btn(c, Btn.BARE, null, t, t, new Runnable() { @Override public void run() { open(t); } });
            in.addView(tabs[i], Ui.line(-2, 48, 0, 0, 0, 0, 0));
        }
        strip.addView(in);
        page.addView(strip, Ui.line(-1, 48, 0, 0, 10, 0, 4));
        bottom = new FrameLayout(c);
        page.addView(bottom, Ui.line(-1, 0, 1, 0, 0, 0, 0));
        paint();
        open(tab);
    }

    @Override public boolean back() {
        if (bottom.getChildAt(0) instanceof ColorPicker) { open(tab); return true; }
        return false;
    }

    @Override public void hidden() { removeCallbacks(commit); commit(); }

    // ---- changes and undo

    /** Call before touching the skin. A drag counts as one change. */
    private void begin() {
        if (gesture) return;
        undo.push(skin.toJson());
        if (undo.size() > UNDO) undo.removeLast();
        redo.clear();
    }

    private void change(Skin.Key k, Object v, boolean done) {
        begin();
        gesture = !done;
        skin.set(k.id, v);
        changed(k.section.equals("Interface"));
    }

    private void changeHud(String field, Object v, boolean done) {
        begin();
        gesture = !done;
        skin.setHud(element, field, v);
        changed(false);
    }

    private void changed(boolean theme) {
        paint();
        if (theme) { Ui.apply(getContext(), skin); Ui.retheme(shell.root); }
        removeCallbacks(commit);
        postDelayed(commit, 500);
    }

    private void step(Deque<String> from, Deque<String> to) {
        if (from.isEmpty()) return;
        to.push(skin.toJson());
        skin = shell.store.with(skin, from.pop());
        changed(true);
        open(tab);
    }

    private void paint() {
        BoardArt art = new BoardArt(skin);
        board.set(art);
        hud.skin(skin, art.backdrop());
        handle.invalidate();
        back.setEnabled(!undo.isEmpty());
        forward.setEnabled(!redo.isEmpty());
        back.invalidate();
        forward.invalidate();
    }

    private void commit() {
        try { shell.store.save(skin); } catch (IOException e) { shell.toast("Could not save the skin: " + e.getMessage()); }
        shell.useSkin(skin.copy());
    }

    // ---- lower half: rows of the open tab, or a colour picker

    private void open(String t) {
        tab = t;
        boolean h = t.equals("HUD");
        for (int i = 0; i < TABS.length; i++) tabs[i].setSelected(TABS[i].equals(t));
        hud.ghosts(h);
        handle.setVisibility(h ? VISIBLE : GONE);
        strip.post(new Runnable() { @Override public void run() { for (Btn b : tabs) if (b.isSelected()) strip.smoothScrollTo(b.getLeft() - (strip.getWidth() - b.getWidth()) / 2, 0); } });
        ((LinearLayout.LayoutParams) stage.getLayoutParams()).weight = h ? 1.7f : 1;
        stage.requestLayout();
        LinearLayout rows = new LinearLayout(getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, 0, 0, Ui.px(24));
        if (h) hudRows(rows);
        else for (Skin.Key k : Skin.KEYS) if (k.section.equals(t) && skin.active(k)) rows.addView(row(k));
        ScrollView old = bottom.getChildAt(0) instanceof ScrollView ? (ScrollView) bottom.getChildAt(0) : null;
        final int at = old != null && t.equals(old.getTag()) ? old.getScrollY() : 0;
        final ScrollView s = new ScrollView(getContext());
        s.setTag(t);
        s.addView(rows);
        bottom.removeAllViews();
        bottom.addView(s);
        s.post(new Runnable() { @Override public void run() { s.scrollTo(0, at); } });
    }

    private View row(final Skin.Key k) {
        final Context c = getContext();
        switch (k.type) {
            case COLOR:
                return new Rows.Swatch(c, k.label, skin.color(k.id), new Runnable() {
                    @Override public void run() {
                        pick(k.label, skin.color(k.id), new ColorPicker.OnColor() { @Override public void set(int v, boolean done) { change(k, Skin.hex(v), done); } });
                    }
                });
            case FLAG:
                return new Rows.Switch(c, k.label, null, skin.flag(k.id), new Rows.OnFlag() { @Override public void set(boolean v) { change(k, v, true); open(tab); } });
            case PICK:
                return new Rows.Pick(c, k.label, k.options, Math.round(skin.num(k.id)), new Rows.OnPick() { @Override public void set(int i) { change(k, (double) i, true); } });
            case IMAGE:
                final boolean has = skin.image(k.id) != null;
                return new Rows.Action(c, has ? "close" : "image", has ? "Remove " + k.label.toLowerCase(java.util.Locale.ROOT) : k.label, has ? null : "Choose a picture from this phone", new Runnable() {
                    @Override public void run() { if (has) { change(k, "", true); open(tab); } else pickImage(k); }
                });
            default:
                final boolean dependents = k.id.equals("tileBorder");
                return new Rows.Slide(c, k.label, k.min, k.max, skin.num(k.id), k.max <= 1.5f, new Rows.OnNum() {
                    @Override public void set(float v, boolean done) {
                        change(k, (double) v, done);
                        if (done && dependents) open(tab);
                    }
                });
        }
    }

    private void pick(String title, int color, ColorPicker.OnColor f) {
        Set<Integer> used = new LinkedHashSet<>();
        for (Skin.Key k : Skin.KEYS) if (k.type == Skin.Type.COLOR && used.size() < 8) used.add(skin.color(k.id));
        int[] u = new int[used.size()];
        int i = 0;
        for (int v : used) u[i++] = v;
        bottom.removeAllViews();
        bottom.addView(new ColorPicker(getContext(), title, color, u, f, new Runnable() { @Override public void run() { open(tab); } }));
    }

    private void pickImage(final Skin.Key k) {
        shell.pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), new Shell.OnUri() {
            @Override public void use(android.net.Uri uri) throws IOException {
                shell.store.setImage(skin, k.id, uri);
                change(k, k.id + ".png", true);
                open(tab);
            }
        });
    }

    private void hudRows(LinearLayout rows) {
        final HorizontalScrollView strip = new HorizontalScrollView(getContext());
        strip.setHorizontalScrollBarEnabled(false);
        LinearLayout in = new LinearLayout(getContext());
        in.setPadding(Ui.px(12), 0, Ui.px(12), 0);
        for (final Skin.Hud h : Skin.HUD) {
            final Btn b = new Btn(getContext(), Btn.SOFT, null, h.label, h.label, new Runnable() { @Override public void run() { element = h.id; open("HUD"); handle.invalidate(); } });
            b.setSelected(h.id.equals(element));
            if (b.isSelected()) strip.post(new Runnable() { @Override public void run() { strip.scrollTo(b.getLeft() - (strip.getWidth() - b.getWidth()) / 2, 0); } });
            in.addView(b, Ui.line(-2, 48, 0, 0, 0, 4, 0));
        }
        strip.addView(in);
        rows.addView(strip, Ui.line(-1, 48, 0, 0, 4, 0, 4));
        if (element.equals("pause")) rows.addView(new Label(getContext(), "Always shown, so a song can be paused.", 14, Label.DIM), Ui.line(-1, -2, 0, 16, 12, 16, 8));
        else rows.addView(new Rows.Switch(getContext(), "Show", null, skin.hudOn(element), new Rows.OnFlag() { @Override public void set(boolean v) { changeHud("on", v, true); } }));
        rows.addView(new Rows.Slide(getContext(), "Size", 0.5f, 2.5f, skin.hudScale(element), true, new Rows.OnNum() { @Override public void set(float v, boolean done) { changeHud("s", (double) v, done); } }));
        rows.addView(new Rows.Swatch(getContext(), "Colour", skin.hudColor(element), new Runnable() {
            @Override public void run() {
                int now = skin.hudColor(element);
                pick("Colour", now == 0 ? 0xffffffff : now, new ColorPicker.OnColor() { @Override public void set(int v, boolean done) { changeHud("c", Skin.hex(v), done); } });
            }
        }));
        if (skin.hudColor(element) != 0) rows.addView(new Rows.Action(getContext(), "undo", "Use automatic colour", null, new Runnable() { @Override public void run() { changeHud("c", "", true); open("HUD"); } }));
    }

    /** Selection and dragging of HUD elements, right on the preview board; snaps to the edges and the centre. */
    private final class HudHandle extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float dx, dy, downX, downY;
        private boolean moving, snapX;

        HudHandle(Context c) { super(c); setContentDescription("HUD layout. Drag an element to move it"); }

        private int index() { for (int i = 0; i < Skin.HUD.length; i++) if (Skin.HUD[i].id.equals(element)) return i; throw new IllegalStateException(element); }

        @Override protected void onDraw(Canvas c) {
            RectF b = hud.bounds(index());
            if (b.isEmpty()) { postInvalidateOnAnimation(); return; } // the HUD has not been laid out yet
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(2));
            p.setColor(Ui.accent);
            float m = Ui.dp(4);
            c.drawRect(b.left - m, b.top - m, b.right + m, b.bottom + m, p);
            if (moving && snapX) c.drawLine(getWidth() / 2f, 0, getWidth() / 2f, getHeight(), p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    int hit = -1;
                    float best = Ui.dp(28);
                    for (int i = 0; i < Skin.HUD.length; i++) {
                        RectF b = hud.bounds(i);
                        if (b.isEmpty() || !skin.hudOn(Skin.HUD[i].id)) continue;
                        float d = Math.max(Math.max(b.left - e.getX(), e.getX() - b.right), Math.max(b.top - e.getY(), e.getY() - b.bottom));
                        if (d < best) { best = d; hit = i; }
                    }
                    if (hit < 0) return true;
                    if (!element.equals(Skin.HUD[hit].id)) { element = Skin.HUD[hit].id; open("HUD"); }
                    dx = e.getX() - hud.bounds(hit).left;
                    dy = e.getY() - hud.bounds(hit).top;
                    downX = e.getX();
                    downY = e.getY();
                    moving = false;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!moving && Math.hypot(e.getX() - downX, e.getY() - downY) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) return true;
                    if (!moving) { moving = true; begin(); gesture = true; }
                    RectF b = hud.bounds(index());
                    float x = unit((e.getX() - dx) / Math.max(1, getWidth() - b.width())), y = unit((e.getY() - dy - hud.getPaddingTop()) / Math.max(1, getHeight() - hud.getPaddingTop() - b.height()));
                    snapX = Math.abs(x - 0.5f) < 0.03f;
                    if (snapX) x = 0.5f;
                    skin.setHud(element, "x", (double) x);
                    skin.setHud(element, "y", (double) y);
                    changed(false);
                    return true;
                default:
                    moving = gesture = false;
                    invalidate();
            }
            return true;
        }

        private float unit(float v) { return v < 0.015f ? 0 : v > 0.985f ? 1 : v; }
    }
}
