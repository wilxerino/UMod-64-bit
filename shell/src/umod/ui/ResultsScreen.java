package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;

import java.util.List;

import umod.app.Shell;
import umod.song.Scores;
import umod.song.Song;

/** What the engine reported for the last run, and where it stands among the local scores of that song. */
public final class ResultsScreen extends Screen {
    public ResultsScreen(final Shell shell, final Song song, Scores.Run run, int bestBefore, String after) {
        super(shell);
        addView(new Board(getContext(), song, run, shell.scores, bestBefore, after), Ui.at(-1, -1, 0, 0, 0, 0, 84));
        LinearLayout l = new LinearLayout(getContext());
        l.addView(new Btn(getContext(), Btn.SOFT, "back", "Songs", "Back to songs", new Runnable() { @Override public void run() { shell.back(); } }), Ui.line(0, 60, 1, 16, 0, 5, 0));
        l.addView(new Btn(getContext(), Btn.MAIN, "retry", "Retry", "Retry", new Runnable() { @Override public void run() { shell.play(song); } }), Ui.line(0, 60, 1.4f, 5, 0, 16, 0));
        addView(l, Ui.at(-1, 60, Gravity.BOTTOM, 0, 0, 0, 14));
    }

    @Override public boolean lively() { return true; }

    private static final class Board extends Tap {
        private static final float COUNT = 0.7f;
        private final Song song;
        private final Scores.Run run;
        private final List<Scores.Run> all;
        private final int rank;
        private final String verdict, mods;
        private final Spring in = new Spring(18);
        private final TextPaint title = Ui.paint(Ui.display, 28, Ui.text), artist = Ui.paint(Ui.body, 15, Ui.dim), letter = Ui.paint(Ui.display, 150, Ui.accent),
                score = Ui.paint(Ui.display, 62, Ui.text), value = Ui.paint(Ui.display, 26, Ui.text), name = Ui.paint(Ui.body, 13.5f, Ui.dim), row = Ui.paint(Ui.strong, 15.5f, Ui.text);
        private final String[] lines;
        private long start;
        private StaticLayout head;
        private String by = "", went;

        Board(Context c, Song song, Scores.Run run, Scores scores, int bestBefore, String after) {
            super(c, "Grade " + run.grade() + ", score " + run.score + ", " + run.tiles + " tiles" + (after == null ? "" : ". " + after), null);
            went = after;
            this.song = song;
            this.run = run;
            all = scores.runs(song.mid);
            boolean endless = run.endless;
            rank = all.indexOf(run);
            mods = run.mods();
            verdict = run.auto ? "Played by Auto, not recorded" : run.tiles == 0 ? "No tile hit, not recorded" : run.slow() ? "Slower than 1x, so not counted as a best" : rank < 0 ? "Outside your top " + Scores.KEEP : bestBefore == 0 ? endless ? "First endless score on this song" : "First score on this song" : run.score > bestBefore
                    ? (endless ? "New endless best, " : "New best, ") + Ui.group(run.score - bestBefore) + " more than before" : "Number " + (rank + 1) + " of your " + all.size() + (endless ? " endless" : "") + " runs, best is " + Ui.group(bestBefore);
            lines = new String[Math.min(5, all.size())];
            for (int i = 0; i < lines.length; i++) lines[i] = Ui.group(all.get(shownAt(i)).score);
            in.to = 1;
            setClickable(true);
        }

        /** The list shows the top five, with this run in the last place when it ranks lower. */
        private int shownAt(int i) { return i == 4 && rank > 4 ? rank : i; }

        @Override public boolean performClick() { start = 1; invalidate(); return super.performClick(); } // skips the count-up

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            int room = Math.round(w - Ui.dp(40));
            head = new StaticLayout(TextUtils.ellipsize(song.title, title, room * 1.86f, TextUtils.TruncateAt.END), title, room, Layout.Alignment.ALIGN_NORMAL, 0.95f, 0, false);
            by = TextUtils.ellipsize(song.subtitle(), artist, room, TextUtils.TruncateAt.END).toString();
        }

        @Override protected void paint(Canvas c, float down) {
            long now = System.nanoTime();
            if (start == 0) start = now;
            float t = Prefs.on(Prefs.MOTION) ? Math.min(1, (now - start) / 1e9f / COUNT) : 1, eased = 1 - (1 - t) * (1 - t) * (1 - t);
            if (in.step() | t < 1) postInvalidateOnAnimation();
            float w = getWidth(), h = getHeight(), x = Ui.dp(20), slide = (1 - in.x) * w;
            c.save();
            c.translate(x, Ui.dp(22));
            head.draw(c);
            c.restore();
            float y = Ui.dp(22) + head.getHeight() + Ui.dp(14);
            c.drawText(by, x, Ui.mid(artist, y), artist);

            // Grade on a slab that comes in from the right; stars and crowns beside it.
            float top = y + Ui.dp(28), tall = Math.min(Ui.dp(176), h * 0.25f), s = tall * Ui.slant;
            P.setColor(Ui.surface);
            c.drawPath(Ui.slab(PATH, x + slide - Ui.dp(60), top, w + Ui.dp(80) + slide, top + tall, Ui.slant, Ui.radius), P);
            String g = run.grade();
            letter.setTextSize(tall * (g.length() == 3 ? 0.66f : 0.9f));
            c.save();
            c.translate(x + slide * 1.3f, Ui.mid(letter, top + tall / 2));
            c.skew(-Ui.slant, 0);
            c.drawText(g, 0, 0, letter);
            c.restore();
            float gap = Ui.dp(44), px = w - Ui.dp(34) - 2 * gap + slide * 1.5f;
            for (int i = 0; i < 3; i++) {
                float pop = Math.max(0, Math.min(1, t * 4 - i * 0.6f));
                P.setColor(i < run.stars ? Ui.accent : Ui.faint);
                Ui.star(c, px + i * gap, top + tall * (run.endless ? 0.34f : 0.5f), Ui.dp(17) * (i < run.stars ? 0.6f + 0.4f * pop : 1), P);
                if (!run.endless) continue; // crowns can only be won there
                P.setColor(i < run.crowns ? Ui.accent : Ui.faint);
                Ui.crown(c, px + i * gap, top + tall * 0.7f, Ui.dp(15) * (i < run.crowns ? 0.6f + 0.4f * pop : 1), P);
            }

            y = top + tall + Ui.dp(48);
            c.drawText(Ui.group(Math.round(run.score * eased)), x, Ui.mid(score, y), score);
            y += Ui.dp(42);
            row.setColor(Ui.text);
            c.drawText(mods, w - Ui.dp(20) - row.measureText(mods), Ui.mid(row, y - Ui.dp(42)), row);
            row.setColor(rank == 0 && !run.slow() ? Ui.accent : Ui.dim);
            c.drawText(verdict, x, Ui.mid(row, y), row);

            if (went != null) { y += Ui.dp(22); c.drawText(went + ", not counted", x, Ui.mid(name, y), name); }

            y += Ui.dp(44);
            c.drawText(Ui.group(Math.round(run.tiles * eased)), x, Ui.mid(value, y), value);
            c.drawText("Tiles", x, Ui.mid(name, y + Ui.dp(22)), name);
            if (run.maxTps > 0) {
                c.drawText(Ui.one(run.maxTps * eased) + "/s", x + Ui.dp(120), Ui.mid(value, y), value);
                c.drawText("Top speed", x + Ui.dp(120), Ui.mid(name, y + Ui.dp(22)), name);
            }

            float rh = Ui.dp(36);
            y += Ui.dp(58);
            for (int i = 0; i < lines.length && y + rh <= h; i++, y += rh) {
                int at = shownAt(i);
                Scores.Run r = all.get(at);
                boolean me = r == run;
                if (me) { P.setColor(Ui.accent); c.drawPath(Ui.slab(PATH, x - Ui.dp(12), y + Ui.dp(2), w - Ui.dp(8), y + rh - Ui.dp(2), Ui.slant, Ui.radius), P); }
                row.setColor(me ? Ui.onAccent : Ui.text);
                float cy = Ui.mid(row, y + rh / 2);
                c.drawText(r.slow() ? "–" : String.valueOf(at + 1), x + Ui.dp(4), cy, row);
                c.drawText(lines[i], x + Ui.dp(44), cy, row);
                c.drawText(r.grade(), x + Ui.dp(150), cy, row);
                String n = r.tiles == 1 ? "1 tile" : Ui.group(r.tiles) + " tiles";
                if (r.speed != 1) n = Scores.times(r.speed) + ",  " + n;
                c.drawText(n, w - Ui.dp(24) - row.measureText(n), cy, row);
            }
        }
    }
}
