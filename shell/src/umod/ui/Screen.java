package umod.ui;

import android.widget.FrameLayout;

import umod.app.Shell;

/** A full-size page of the shell. Shell pads it clear of cutouts and the keyboard. */
public abstract class Screen extends FrameLayout {
    protected final Shell shell;

    protected Screen(Shell shell) {
        super(shell.act);
        this.shell = shell;
        setClipToPadding(false);
        setClipChildren(false);
    }

    /** Called when the page becomes the top one, also after coming back to it. */
    public void shown() {}
    public void hidden() {}
    /** The keyboard opened or closed. */
    public void typing(boolean on) {}
    /** Returns true when the page used the back press itself. */
    public boolean back() { return false; }
    /** Whether the backdrop drifts behind this page. */
    public boolean lively() { return false; }
}
