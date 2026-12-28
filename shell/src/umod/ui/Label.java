package umod.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.TextView;

/** Text whose colour and face follow the theme. */
public final class Label extends TextView implements Ui.Themed {
    public static final int TITLE = 0, BODY = 1, DIM = 2, STRONG = 3;
    private final int role;
    private final float size;

    public Label(Context c, CharSequence text, float size, int role) {
        super(c);
        this.role = role;
        this.size = size;
        setText(text);
        setIncludeFontPadding(false);
        if (role == TITLE) { setMaxLines(2); setEllipsize(TextUtils.TruncateAt.END); }
        else setLineSpacing(0, 1.2f);
        theme();
    }

    @Override public void theme() {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.dp(size));
        setTypeface(role == TITLE ? Ui.display : role == STRONG ? Ui.strong : Ui.body, Typeface.NORMAL);
        setTextColor(role == DIM ? Ui.dim : Ui.text);
    }
}
