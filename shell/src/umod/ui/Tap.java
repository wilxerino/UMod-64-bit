package umod.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** Base of everything pressable that is drawn by hand: press spring, haptics, accessibility role. */
public abstract class Tap extends View {
    protected static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);
    protected static final Path PATH = new Path();
    protected final Spring press = new Spring(38);

    protected Tap(Context c, String description, final Runnable action) {
        super(c);
        setContentDescription(description);
        setFocusable(true);
        if (action != null) setOnClickListener(new OnClickListener() {
            @Override public void onClick(View v) { Ui.buzz(v); action.run(); }
        });
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        if (press == null) return; // called from the View constructor
        press.to = isPressed() || isFocused() && !isInTouchMode() ? 1 : 0;
        invalidate();
    }

    @Override protected final void onDraw(Canvas c) {
        if (press.step()) postInvalidateOnAnimation();
        paint(c, press.x);
    }

    /** @param down 0 released .. 1 fully pressed */
    protected abstract void paint(Canvas c, float down);

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(isSelected() ? "android.widget.RadioButton" : "android.widget.Button");
    }
}
