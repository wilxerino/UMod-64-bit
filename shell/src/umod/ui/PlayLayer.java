package umod.ui;

import android.graphics.Canvas;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import umod.app.Shell;
import umod.engine.Engine;
import umod.song.Song;

/** Everything above the engine while a song loads or plays. Touches outside the pause button fall through to it. */
public final class PlayLayer extends FrameLayout {
    private static final int PATIENCE_MS = 15000;
    private final Shell shell;
    private final HudView hud;
    private final Tap pause;
    private final LinearLayout cover, menu;
    private final Label title, artist, status, hint, auto;
    private final Btn cancel;
    private final RectF box = new RectF();
    private int ink;
    private boolean live, paused;
    private final Runnable late = new Runnable() {
        @Override public void run() { status.setText("The song has not started. It may be missing from this build."); }
    };

    public PlayLayer(final Shell shell) {
        super(shell.act);
        this.shell = shell;
        hud = new HudView(getContext(), false);
        addView(hud, new LayoutParams(-1, -1));
        pause = new Tap(getContext(), "Pause", new Runnable() { @Override public void run() { pause(); } }) {
            @Override protected void paint(Canvas c, float down) {
                box.set(0, 0, getWidth(), getHeight());
                HudView.pause(c, box, Ui.alpha(ink, 1 - 0.4f * down));
            }
        };
        addView(pause, new LayoutParams(0, 0));

        hint = new Label(getContext(), "Tap the first tile to start", 17, Label.STRONG);
        auto = new Label(getContext(), "Auto", 17, Label.STRONG);
        hint.setVisibility(GONE);
        addView(hint, Ui.at(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, 0));
        addView(auto, Ui.at(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, 20));
        hud.onPhase(new Runnable() { @Override public void run() { hint.setVisibility(live && hud.phase() == Engine.State.WAITING ? VISIBLE : GONE); } });

        cover = column(new LinearLayout(getContext()));
        cover.setPadding(Ui.px(32), 0, Ui.px(32), 0);
        title = new Label(getContext(), "", 34, Label.TITLE);
        artist = new Label(getContext(), "", 16, Label.DIM);
        status = new Label(getContext(), "", 15, Label.BODY);
        cancel = new Btn(getContext(), Btn.SOFT, null, "Cancel", "Cancel", new Runnable() { @Override public void run() { shell.leaveSong(); } });
        cover.addView(title, Ui.line(-1, -2, 0, 0, 0, 0, 6));
        cover.addView(artist, Ui.line(-1, -2, 0, 0, 0, 0, 40));
        cover.addView(status, Ui.line(-1, -2, 0, 0, 0, 0, 16));
        cover.addView(cancel, Ui.line(-2, 52, 0, 0, 0, 0, 0));

        menu = column(new LinearLayout(getContext()) { // while it fades out, touches already go to the board
            @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { return paused && super.dispatchTouchEvent(e); }
        });
        menu.setPadding(Ui.px(40), 0, Ui.px(40), 0);
        menu.addView(new Label(getContext(), "Paused", 34, Label.TITLE), Ui.line(-1, -2, 0, 0, 0, 0, 24));
        item(Btn.MAIN, "play", "Resume", new Runnable() { @Override public void run() { resume(); } });
        item(Btn.SOFT, "retry", "Retry", new Runnable() { @Override public void run() { shell.play(shell.current); } });
        item(Btn.SOFT, "exit", "Quit", new Runnable() { @Override public void run() { quit(); } });
        setVisibility(GONE);
    }

    private LinearLayout column(LinearLayout l) {
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setClickable(true); // nothing underneath may be touched while it is up
        addView(l, new LayoutParams(-1, -1));
        return l;
    }

    private void item(int kind, String icon, String label, Runnable r) {
        menu.addView(new Btn(getContext(), kind, icon, label, label, r), Ui.line(-1, 60, 0, 0, 0, 0, 12));
    }

    /** Covers the screen until the engine reports the board. */
    public void load(Song s, boolean isAuto, String mods) {
        int back = shell.art.backdrop();
        ink = Ui.lum(back) > 0.4f ? 0xff1a1f22 : 0xffffffff;
        hud.skin(shell.skin, back);
        hud.unit(Ui.D);
        hud.title(s.title);
        hud.setPadding(0, shell.insetTop(), 0, shell.insetBottom());
        title.setText(s.title);
        artist.setText(s.subtitle());
        status.setText(mods.isEmpty() ? "Loading" : "Loading with " + mods);
        auto.setText(mods);
        auto.setVisibility(isAuto ? VISIBLE : GONE);
        for (Label l : new Label[]{hint, auto}) { // readable on any board: the board's own colour behind its ink
            l.setTextColor(ink);
            l.setBackgroundColor(Ui.alpha(back, 0.8f));
            l.setPadding(Ui.px(14), Ui.px(8), Ui.px(14), Ui.px(8));
        }
        cover.setBackgroundColor(Ui.bg);
        menu.setBackgroundColor(Ui.alpha(Ui.bg, 0.88f));
        live = paused = false;
        removeCallbacks(late);
        postDelayed(late, PATIENCE_MS);
        hint.setVisibility(GONE);
        menu.animate().cancel();
        menu.setVisibility(GONE);
        cover.animate().cancel();
        cover.setAlpha(1);
        cover.setVisibility(VISIBLE);
        pause.setVisibility(GONE);
        hud.setVisibility(GONE);
        hud.run(false);
        setVisibility(VISIBLE);
    }

    public void started() {
        removeCallbacks(late);
        live = true;
        int hudColor = shell.skin.hudColor("pause");
        if (hudColor != 0) ink = hudColor;
        HudView.pauseBox(shell.skin, box, getWidth(), getHeight(), shell.insetTop(), shell.insetBottom());
        LayoutParams p = (LayoutParams) pause.getLayoutParams();
        p.width = Math.round(box.width());
        p.height = Math.round(box.height());
        p.leftMargin = Math.round(box.left);
        p.topMargin = Math.round(box.top);
        pause.setLayoutParams(p);
        p = (LayoutParams) hint.getLayoutParams();
        p.bottomMargin = Math.round(getHeight() * 0.11f); // the row below the first tile is always empty
        hint.setLayoutParams(p);
        pause.setVisibility(VISIBLE);
        hud.setVisibility(Prefs.on(Prefs.HUD) ? VISIBLE : GONE);
        hud.run(true);
        fade(cover, false);
    }

    public void ended() {
        live = paused = false;
        removeCallbacks(late);
        hud.run(false);
        setVisibility(GONE);
    }

    public boolean paused() { return paused; }

    public void pause() {
        if (paused || !live) return;
        paused = true;
        Engine.pause();
        hud.run(false);
        pause.setVisibility(GONE);
        menu.setAlpha(0);
        fade(menu, true);
    }

    private void resume() {
        paused = false;
        fade(menu, false);
        pause.setVisibility(VISIBLE);
        hud.run(true);
        Engine.resume();
    }

    private void quit() {
        Runnable go = new Runnable() { @Override public void run() { shell.leaveSong(); } };
        if (Prefs.on(Prefs.CONFIRM_QUIT)) Sheet.confirm(shell, "Quit this song?", "A run you quit is not recorded.", "Quit", "Keep playing", true, go);
        else go.run();
    }

    public void back() {
        if (!live) shell.leaveSong();
        else if (paused) resume();
        else pause();
    }

    private static void fade(final View v, final boolean in) {
        v.animate().cancel();
        v.setVisibility(VISIBLE);
        v.animate().alpha(in ? 1 : 0).setDuration(Prefs.on(Prefs.MOTION) ? 150 : 0).withEndAction(in ? null : new Runnable() {
            @Override public void run() { v.setVisibility(GONE); }
        });
    }
}
