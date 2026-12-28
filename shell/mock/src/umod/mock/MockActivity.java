package umod.mock;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.FrameLayout;

import umod.app.Shell;
import umod.engine.Engine;

/** Hosts the shell above a simulated engine, the way UmodActivity hosts it above the real one. */
public final class MockActivity extends Activity {
    private Shell shell;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        FrameLayout root = new FrameLayout(this);
        MockBackend engine = new MockBackend(this);
        root.addView(engine.view(), new FrameLayout.LayoutParams(-1, -1));
        Engine.use(engine);
        setContentView(root);
        shell = new Shell(this, root);
    }

    @Override protected void onResume() { super.onResume(); shell.onResume(); }
    @Override protected void onPause() { shell.onPause(); super.onPause(); }
    @Override protected void onDestroy() { shell.onDestroy(); super.onDestroy(); }
    @Override public void onBackPressed() { if (!shell.onBackPressed()) super.onBackPressed(); }
    @Override protected void onActivityResult(int req, int res, Intent data) { super.onActivityResult(req, res, data); shell.onActivityResult(req, res, data); }
}
