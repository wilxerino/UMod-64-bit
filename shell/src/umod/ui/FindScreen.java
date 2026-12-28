package umod.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import umod.app.Shell;
import umod.song.MidiSites;

/** Searches all MIDI sites at once; a tapped result is fetched and imported like a file. */
public final class FindScreen extends Screen {
    private static final int PATIENCE = 2500; // ms a slow site may hold up the others' results

    private final Handler main = new Handler(Looper.getMainLooper());
    private final SelectScreen.Field search;
    private final LinearLayout list;
    private final ScrollView scroll;
    private final Label status;
    private final Btn more;
    private Round round;

    /** One lot of results from every site that still has some. All on the main thread except the requests. */
    private final class Round implements Runnable {
        final List<MidiSites.Search> asked = new ArrayList<>(), open = new ArrayList<>(), left = new ArrayList<>();
        final List<List<MidiSites.Hit>> lots = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        boolean late; // results are shown as they come from now on
        String news = "";

        Round(List<MidiSites.Search> from) {
            asked.addAll(from);
            open.addAll(from);
            for (final MidiSites.Search s : from) new Thread("umod-find") {
                @Override public void run() {
                    List<MidiSites.Hit> l = new ArrayList<>();
                    String error = null;
                    try { l = s.next(); }
                    catch (IOException e) { Log.w("umod", "search failed", e); error = e.getMessage(); }
                    final List<MidiSites.Hit> found = l;
                    final String message = error;
                    main.post(new Runnable() { @Override public void run() { answer(s, found, message); } });
                }
            }.start();
            main.postDelayed(this, PATIENCE);
        }

        private void answer(MidiSites.Search s, List<MidiSites.Hit> found, String error) {
            if (this != round) return;
            open.remove(s);
            lots.add(found);
            if (late && !found.isEmpty() && list.getChildCount() > 0) news = found.size() + " more from " + s.site.name + " at the end of the list";
            if (error != null) errors.add(error);
            else if (s.more()) left.add(s);
            if (open.isEmpty()) main.removeCallbacks(this);
            if (open.isEmpty() || late) run();
        }

        /** Shows what has arrived, the sites taking turns. */
        @Override public void run() {
            if (this != round) return;
            late = true;
            for (int i = 0, any = 1; any > 0; i++) {
                any = 0;
                for (List<MidiSites.Hit> l : lots) if (i < l.size()) { add(l.get(i)); any++; }
            }
            lots.clear();
            StringBuilder s = new StringBuilder(news);
            if (!open.isEmpty()) s.append(s.length() > 0 ? "\n" : "").append(open.size() > 1 ? "Still searching" : "Still searching " + open.get(0).site.name);
            else if (list.getChildCount() == 0 && left.isEmpty() && errors.size() < asked.size()) s.append("Nothing found. Try fewer words, or the artist.");
            for (String e : errors) s.append(s.length() > 0 ? "\n" : "").append(e).append('.');
            if (errors.size() == asked.size()) s.append("\nCheck your internet connection.");
            say(s.toString());
            more.setVisibility(open.isEmpty() && !left.isEmpty() ? VISIBLE : GONE);
        }
    }

    public FindScreen(final Shell shell) {
        super(shell);
        Context c = getContext();
        LinearLayout page = new LinearLayout(c);
        page.setOrientation(LinearLayout.VERTICAL);
        addView(page, new LayoutParams(-1, -1));
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(new Btn(c, Btn.BARE, "back", null, "Back", new Runnable() { @Override public void run() { shell.back(); } }), Ui.line(48, 48, 0, 4, 0, 4, 0));
        bar.addView(new Label(c, "Find MIDI files", 28, Label.TITLE), Ui.line(0, -2, 1, 0, 0, 12, 0));
        page.addView(bar, Ui.line(-1, 48, 0, 0, 8, 0, 8));
        LinearLayout row = new LinearLayout(c);
        search = new SelectScreen.Field(c, "Song or artist");
        row.addView(search, Ui.line(0, 48, 1, 12, 0, 6, 0));
        row.addView(new Btn(c, Btn.MAIN, null, "Search", "Search the MIDI sites", new Runnable() { @Override public void run() { find(); } }), Ui.line(-2, 48, 0, 0, 0, 12, 0));
        page.addView(row, Ui.line(-1, 48, 0, 0, 0, 0, 12));
        status = new Label(c, "", 14.5f, Label.DIM);
        if (android.os.Build.VERSION.SDK_INT >= 19) status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        page.addView(status, Ui.line(-1, -2, 0, 20, 0, 20, 8));
        scroll = new ScrollView(c);
        LinearLayout all = new LinearLayout(c);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setPadding(0, 0, 0, Ui.px(24));
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        all.addView(list);
        more = new Btn(c, Btn.SOFT, null, "More results", "More results", new Runnable() { @Override public void run() { more.setVisibility(GONE); say("Searching"); round = new Round(round.left); } });
        more.setVisibility(GONE);
        all.addView(more, Ui.line(-1, 48, 0, 12, 12, 12, 0));
        scroll.addView(all);
        page.addView(scroll, Ui.line(-1, 0, 1, 4, 0, 4, 0));
        say("Searches bitmidi.com and midisfree.com, where people share MIDI files. Quality varies. Your words are sent to these two sites; nothing else in the app uses the internet.");
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int a, KeyEvent e) { if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) find(); return true; }
        });
    }

    @Override public void shown() { if (search.length() == 0) { search.requestFocus(); shell.keyboard(search); } }
    @Override public void hidden() { shell.keyboard(null); }

    private void say(String s) { status.setText(s); status.setVisibility(s.isEmpty() ? GONE : VISIBLE); }

    private void find() {
        String words = search.getText().toString().trim();
        if (words.isEmpty()) return;
        search.clearFocus();
        shell.keyboard(null);
        list.removeAllViews();
        more.setVisibility(GONE);
        scroll.scrollTo(0, 0);
        say("Searching");
        List<MidiSites.Search> l = new ArrayList<>();
        for (MidiSites.Site s : MidiSites.Site.values()) l.add(new MidiSites.Search(s, words));
        round = new Round(l);
    }

    private void add(final MidiSites.Hit h) {
        String hint = h.site.name + (h.plays < 0 ? "" : h.plays == 1 ? ", 1 play" : ", " + Ui.group(h.plays) + " plays");
        list.addView(new Rows.Action(getContext(), "import", h.title, hint, new Runnable() { @Override public void run() { shell.importSong(h); } }), Ui.line(-1, -2, 0, 0, 0, 0, 0));
    }
}
