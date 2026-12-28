package umod.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import com.cmplay.tile2.ui.AppActivity;
import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLDisplay;
import org.cocos2dx.lib.Cocos2dxGLSurfaceView;
import umod.engine.Engine;
import umod.engine.NativeBackend;

/**
 * The only activity: the engine's GLSurfaceView at the bottom, the shell's views above it.
 * Shell is created before the GL thread exists, so libumod.so (loaded by NativeBackend) is in place before the
 * engine boots.
 */
public final class UmodActivity extends AppActivity {
    private Shell shell;
    private NativeBackend engine;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(null); // no saved fragments or views: the process is never reused (see onDestroy)
        goFullscreen();
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        for (int i = 0; i < mFrameLayout.getChildCount(); i++) {
            View v = mFrameLayout.getChildAt(i);
            v.setFocusable(false); // no key ever reaches the engine; its hidden text field cannot open a keyboard
            if (v != mGLSurfaceView) v.setVisibility(View.GONE);
        }
        FrameLayout root = new FrameLayout(this);
        mFrameLayout.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        engine = new NativeBackend(mGLSurfaceView, getFilesDir());
        Engine.use(engine);
        shell = new Shell(this, root);
        shell.open(getIntent());
    }

    @Override public Cocos2dxGLSurfaceView onCreateView() {
        Cocos2dxGLSurfaceView v = new Cocos2dxGLSurfaceView(this) {
            @Override public void setEGLConfigChooser(int r, int g, int b, int a, int depth, int stencil) {
                // Cocos2dxActivity forces a config without stencil on emulators: keep ours
            }
        };
        v.setEGLConfigChooser(new Rgb888());
        v.setPreserveEGLContextOnPause(true);
        v.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) { }
            @Override public void surfaceDestroyed(SurfaceHolder h) { }
            @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) {
                voteFrameRate();
            }
        });
        return v;
    }

    /** Runs on the engine's GL thread, before its next frame. */
    public void onEngineThread(Runnable r) { mGLSurfaceView.queueEvent(r); }

    @Override protected void onResume() {
        super.onResume();
        ((AudioManager) getSystemService(Context.AUDIO_SERVICE))
                .requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        engine.foreground(true);
        shell.onResume();
    }

    @Override protected void onPause() {
        shell.onPause();
        engine.foreground(false);
        ((AudioManager) getSystemService(Context.AUDIO_SERVICE)).abandonAudioFocus(null);
        super.onPause();
    }

    @Override protected void onDestroy() {
        shell.onDestroy();
        super.onDestroy();
        // The engine keeps static references to its first activity and cannot start twice in one process.
        Process.killProcess(Process.myPid());
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) goFullscreen();
    }

    /** Back belongs to the shell. The focused view would otherwise get it first, and AppActivity asks the engine. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) onBackPressed();
        return true;
    }

    // The super implementations of these three only serve ads, payment, sharing and login.
    @Override public void onBackPressed() {
        if (!shell.onBackPressed()) moveTaskToBack(true); // stays loaded, so coming back is instant
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        shell.onActivityResult(request, result, data);
    }

    @Override protected void onNewIntent(Intent intent) { setIntent(intent); shell.open(intent); }

    private void goFullscreen() {
        WindowManager.LayoutParams p = getWindow().getAttributes();
        int cutout = Build.VERSION.SDK_INT >= 30 ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        if (Build.VERSION.SDK_INT >= 28 && p.layoutInDisplayCutoutMode != cutout) {
            p.layoutInDisplayCutoutMode = cutout;
            getWindow().setAttributes(p);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    /** The shell sets the display mode through the window attributes; the engine's surface asks for the same rate. */
    @Override public void onWindowAttributesChanged(WindowManager.LayoutParams p) {
        super.onWindowAttributesChanged(p);
        voteFrameRate();
    }

    private void voteFrameRate() {
        if (Build.VERSION.SDK_INT < 30 || shell == null || !mGLSurfaceView.getHolder().getSurface().isValid()) return;
        mGLSurfaceView.getHolder().getSurface().setFrameRate(Shell.mode(this).getRefreshRate(), Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
    }

    /** 8 bits per channel (the original asks for RGB565, which bands dark gradients), depth 16+, stencil 8. */
    private static final class Rgb888 implements GLSurfaceView.EGLConfigChooser {
        @Override public EGLConfig chooseConfig(EGL10 egl, EGLDisplay display) {
            for (int bits : new int[] {8, 5}) {
                int[] want = {EGL10.EGL_RED_SIZE, bits, EGL10.EGL_GREEN_SIZE, bits, EGL10.EGL_BLUE_SIZE, bits,
                        EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_STENCIL_SIZE, 8, EGL10.EGL_RENDERABLE_TYPE, 4, EGL10.EGL_NONE};
                EGLConfig[] found = new EGLConfig[64];
                int[] n = new int[1];
                if (!egl.eglChooseConfig(display, want, found, found.length, n) || n[0] == 0) continue;
                for (int i = 0; i < n[0]; i++) { // 10-bit configs sort first
                    if (size(egl, display, found[i], EGL10.EGL_RED_SIZE) == bits
                            && size(egl, display, found[i], EGL10.EGL_SAMPLES) == 0) return found[i];
                }
                return found[0];
            }
            throw new IllegalStateException("no usable EGL config");
        }

        private static int size(EGL10 egl, EGLDisplay d, EGLConfig c, int what) {
            int[] v = new int[1];
            egl.eglGetConfigAttrib(d, c, what, v);
            return v[0];
        }
    }
}
