package umod.ui;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import umod.app.Shell;
import umod.skin.BoardArt;
import umod.skin.Skin;

/** Pick a skin (applies at once), or duplicate, edit, rename, share and delete it. */
public final class SkinsScreen extends Screen {
    private static final int COLUMNS = 3;
    private final BoardPreview board;
    private final Label name, kind;
    private final Btn rename, delete;
    private final LinearLayout grid;
    private final List<Card> cards = new ArrayList<>();

    public SkinsScreen(final Shell shell) {
        super(shell);
        Context c = getContext();
        LinearLayout page = new LinearLayout(c);
        page.setOrientation(LinearLayout.VERTICAL);
        addView(page, new LayoutParams(-1, -1));
        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(new Btn(c, Btn.BARE, "back", null, "Back", new Runnable() { @Override public void run() { shell.back(); } }), Ui.line(48, 48, 0, 8, 0, 4, 0));
        bar.addView(new Label(c, "Skins", 28, Label.TITLE), Ui.line(0, -2, 1, 0, 0, 0, 0));
        bar.addView(new Btn(c, Btn.SOFT, "import", "Import", "Import a skin", new Runnable() { @Override public void run() { importSkin(); } }), Ui.line(-2, 48, 0, 0, 0, 12, 0));
        page.addView(bar, Ui.line(-1, 48, 0, 0, 8, 0, 12));

        LinearLayout top = new LinearLayout(c);
        board = new BoardPreview(c);
        top.addView(board, Ui.line(0, -1, 1, 16, 0, 16, 0));
        LinearLayout side = new LinearLayout(c);
        side.setOrientation(LinearLayout.VERTICAL);
        name = new Label(c, "", 24, Label.TITLE);
        kind = new Label(c, "", 13.5f, Label.DIM);
        side.addView(name, Ui.line(-1, -2, 0, 0, 0, 0, 4));
        side.addView(kind, Ui.line(-1, -2, 0, 0, 0, 0, 0));
        side.addView(new View(c), Ui.line(1, 0, 1, 0, 0, 0, 0));
        action(side, Btn.MAIN, "edit", "Edit", new Runnable() { @Override public void run() { shell.editSkin(shell.skin, "Tiles"); } });
        action(side, Btn.SOFT, "copy", "Duplicate", new Runnable() { @Override public void run() { duplicate(); } });
        rename = action(side, Btn.SOFT, "rename", "Rename", new Runnable() { @Override public void run() { rename(); } });
        action(side, Btn.SOFT, "export", "Export", new Runnable() { @Override public void run() { export(); } });
        delete = action(side, Btn.SOFT, "trash", "Delete", new Runnable() { @Override public void run() { delete(); } });
        top.addView(side, Ui.line(0, -1, 1, 0, 0, 16, 0));
        page.addView(top, Ui.line(-1, 0, 1.15f, 0, 0, 0, 14));

        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(0, 0, 0, Ui.px(16));
        scroll.addView(grid);
        page.addView(scroll, Ui.line(-1, 0, 1, 12, 0, 12, 0));
    }

    private Btn action(LinearLayout to, int style, String icon, String label, Runnable r) {
        Btn b = new Btn(getContext(), style, icon, label, label, r);
        to.addView(b, Ui.line(-1, 48, 0, 0, 8, 0, 0));
        return b;
    }

    @Override public void shown() { fill(); }

    private void fill() {
        grid.removeAllViews();
        cards.clear();
        LinearLayout row = null;
        List<Skin> all = shell.store.all();
        for (int i = 0; i < all.size() || i % COLUMNS != 0; i++) {
            if (i % COLUMNS == 0) { row = new LinearLayout(getContext()); grid.addView(row, Ui.line(-1, 132, 0, 0, 0, 0, 0)); }
            View v = i < all.size() ? new Card(getContext(), all.get(i)) : new View(getContext());
            if (v instanceof Card) cards.add((Card) v);
            row.addView(v, Ui.line(0, -1, 1, 4, 4, 4, 4));
        }
        mark();
    }

    /** Shows which skin is in use. */
    private void mark() {
        Skin s = shell.skin;
        name.setText(s.name());
        kind.setText(s.preset() ? "Built in. Editing makes a copy." : "Your skin");
        board.set(shell.art);
        rename.setEnabled(!s.preset());
        delete.setEnabled(!s.preset());
        for (Card k : cards) k.setSelected(k.skin.id.equals(s.id));
    }

    private void use(Skin s) { shell.useSkin(s); mark(); }

    private void duplicate() {
        try { shell.useSkin(shell.store.duplicate(shell.skin)); fill(); shell.toast("Duplicated"); }
        catch (IOException e) { shell.toast("Could not duplicate the skin: " + e.getMessage()); }
    }

    private void rename() {
        Sheet.prompt(shell, "Rename skin", shell.skin.name(), "Rename", new Sheet.OnText() {
            @Override public void set(String s) {
                shell.skin.rename(s);
                try { shell.store.save(shell.skin); fill(); } catch (IOException e) { shell.toast("Could not rename the skin: " + e.getMessage()); }
            }
        });
    }

    private void delete() {
        final Skin s = shell.skin;
        Sheet.confirm(shell, "Delete " + s.name() + "?", "The skin and its images are removed from this phone.", "Delete", "Keep it", true, new Runnable() {
            @Override public void run() { shell.store.delete(s); Prefs.set(Prefs.SKIN, ""); shell.useSkin(shell.store.active()); fill(); shell.toast("Skin deleted"); }
        });
    }

    private void export() {
        final Skin s = shell.skin;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, s.name().replaceAll("[\\\\/:*?\"<>|]", "_") + ".zip");
        shell.pick(i, new Shell.OnUri() {
            @Override public void use(android.net.Uri uri) throws IOException { shell.store.exportTo(s, uri); shell.toast("Exported " + s.name()); }
        });
    }

    private void importSkin() {
        // Some file managers report zips with a generic type, so everything is offered and the content decides.
        shell.pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), new Shell.OnUri() {
            @Override public void use(android.net.Uri uri) throws IOException {
                Skin s = shell.store.importFrom(uri);
                shell.useSkin(s);
                fill();
                shell.toast("Imported " + s.name());
            }
        });
    }

    /** Miniature of a skin: its board with two tiles and a hold, on its interface colour. */
    private final class Card extends Tap implements Ui.Themed {
        final Skin skin;
        private final BoardArt art;
        private TextPaint type;
        private String cut;

        Card(Context c, final Skin s) {
            super(c, s.name(), new Runnable() { @Override public void run() { use(s); } });
            skin = s;
            art = new BoardArt(s);
            theme();
        }

        @Override public void theme() { type = Ui.paint(Ui.strong, 13.5f, 0); cut = null; }

        @Override protected void paint(Canvas c, float down) {
            float w = getWidth(), h = getHeight(), in = Ui.dp(2 + 2 * down), foot = Ui.dp(32);
            if (cut == null) cut = TextUtils.ellipsize(skin.name(), type, w - Ui.dp(36), TextUtils.TruncateAt.MIDDLE).toString();
            Ui.slab(PATH, in, in, w - in, h - in, 0, Ui.radius + Ui.dp(2));
            P.setColor(isSelected() ? Ui.accent : Ui.raised);
            c.drawPath(PATH, P);
            c.save();
            c.clipPath(Ui.slab(PATH, in + Ui.dp(2), in + Ui.dp(2), w - in - Ui.dp(2), h - foot, 0, Ui.radius));
            art.board(c, w, h);
            art.lines(c, w, h, Ui.D * 0.6f);
            float cw = w / 4, ch = (h - foot) * 0.46f;
            art.tile(c, 0, h - foot - ch, cw, h - foot);
            art.tile(c, cw * 2, h - foot - ch * 2, cw * 3, h - foot - ch);
            art.hold(c, cw * 3, -ch, w, h - foot - ch * 0.3f, ch, 0.35f);
            c.restore();
            type.setColor(isSelected() ? Ui.onAccent : Ui.text);
            c.drawText(cut, in + Ui.dp(8), Ui.mid(type, h - foot / 2 - in / 2), type);
            P.setColor(skin.color("accent"));
            c.drawCircle(w - in - Ui.dp(11), h - foot / 2 - in / 2, Ui.dp(5), P);
        }
    }
}
