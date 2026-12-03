package app.andronix.ubuntuterm;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

/**
 * A row of extra keys (ESC / CTRL / TAB / arrows…) under the terminal.
 * CTRL is sticky: tap CTRL, then a letter, and the letter arrives as a
 * control character — the same behaviour as Termux's extra keys row.
 */
public class ExtraKeysBar extends HorizontalScrollView {

    public interface Listener {
        /** Send raw bytes to the shell. */
        void onKey(String bytes);

        /** CTRL key toggled; the terminal reads it through readControlKey(). */
        void onCtrl();
    }

    private static final int BG = Color.rgb(16, 16, 16);
    private static final int FG = Color.rgb(233, 84, 32); // Ubuntu orange

    private Listener mListener;
    private Button mCtrlButton;

    public ExtraKeysBar(Context context) {
        super(context);
        init();
    }

    /** Constructor used when inflating from XML. */
    public ExtraKeysBar(Context context, android.util.AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(42)));
        setBackgroundColor(BG);
        setHorizontalScrollBarEnabled(false);
    }

    public void setListener(Listener listener) {
        mListener = listener;
        populate();
    }

    public void setCtrlActive(boolean active) {
        if (mCtrlButton != null) {
            mCtrlButton.setTextColor(active ? Color.BLACK : FG);
            mCtrlButton.setBackgroundDrawable(new ColorDrawable(active ? FG : BG));
        }
    }

    private void populate() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));

        row.addView(key("ESC", "\u001b", false));
        mCtrlButton = key("CTRL", null, false);
        mCtrlButton.setOnClickListener(v -> {
            if (mListener != null) {
                mListener.onCtrl();
            }
        });
        row.addView(mCtrlButton);
        row.addView(key("TAB", "\t", false));
        row.addView(key("↑", "\u001b[A", true));
        row.addView(key("↓", "\u001b[B", true));
        row.addView(key("←", "\u001b[D", true));
        row.addView(key("→", "\u001b[C", true));
        row.addView(key("|", "|", true));
        row.addView(key("-", "-", true));
        row.addView(key("~", "~", true));
    }

    private Button key(String label, String bytes, boolean wide) {
        final Context ctx = getContext();
        Button b = new Button(ctx, null, 0);
        b.setText(label);
        b.setTextColor(FG);
        b.setTextSize(13);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackgroundDrawable(new ColorDrawable(BG));
        b.setAllCaps(false);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setGravity(Gravity.CENTER);
        LayoutParams lp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        b.setLayoutParams(lp);
        if (bytes != null) {
            b.setOnClickListener(v -> {
                if (mListener != null) {
                    mListener.onKey(bytes);
                }
            });
        }
        return b;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
