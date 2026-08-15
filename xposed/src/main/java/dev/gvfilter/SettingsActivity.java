package dev.gvfilter;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

public class SettingsActivity extends Activity {

    /**
     * Returns false as written. The module hooks this method in our own process and forces it to
     * return true, so a false result means the module is installed but not actually active in
     * LSPosed -- the single most common reason "nothing happens".
     */
    public static boolean isModuleActive() {
        return false;
    }

    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Google Voice call filter");

        prefs = openPrefs();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);

        boolean active = isModuleActive();
        TextView status = new TextView(this);
        status.setText(active
                ? "Module active"
                : "Module NOT active — enable it in LSPosed and force-stop Google Voice");
        status.setTextColor(active ? Color.parseColor("#2e7d32") : Color.parseColor("#c62828"));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        status.setPadding(0, 0, 0, dp(20));
        root.addView(status);

        if (prefs == null) {
            TextView err = new TextView(this);
            err.setText("Could not open shared preferences in world-readable mode. "
                    + "This needs LSPosed; settings cannot be saved.");
            err.setTextColor(Color.parseColor("#c62828"));
            root.addView(err);
        } else {
            root.addView(makeSwitch(
                    "Block non-contacts",
                    "Reject incoming Google Voice calls from numbers not in your contacts.",
                    Prefs.ENABLED, Prefs.ENABLED_DEFAULT));

            root.addView(makeSwitch(
                    "Block withheld numbers",
                    "Also reject callers with no caller ID at all.",
                    Prefs.REJECT_WITHHELD, Prefs.REJECT_WITHHELD_DEFAULT));

            root.addView(makeSwitch(
                    "Hide the pre-call icon",
                    "Google Voice shows a status bar icon ~2s before the call is screened. "
                            + "Defers it so blocked calls never flash an icon. Allowed calls ring normally.",
                    Prefs.HIDE_PREPARING, Prefs.HIDE_PREPARING_DEFAULT));

            root.addView(makeSwitch(
                    "Allow numbers in call history",
                    "Also allow numbers found in the system call log, not just contacts. "
                            + "Best-effort: depends on Google Voice writing calls to the system log.",
                    Prefs.ALLOW_CALL_HISTORY, Prefs.ALLOW_CALL_HISTORY_DEFAULT));
        }

        TextView hint = new TextView(this);
        hint.setText("\nDecisions are logged. View them in LSPosed → Logs, or over adb with:\n"
                + "adb logcat -s GVContactsOnly\n\n"
                + "Changes take effect on the next incoming call; no restart needed.");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hint.setPadding(0, dp(24), 0, 0);
        root.addView(hint);

        ScrollView scroller = new ScrollView(this);
        scroller.addView(root);
        setContentView(scroller);
    }

    @SuppressWarnings("deprecation")
    private SharedPreferences openPrefs() {
        try {
            // MODE_WORLD_READABLE is deprecated and throws on stock Android, but LSPosed
            // intercepts it so the hook running inside Google Voice can read these values.
            return getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE);
        } catch (Throwable t) {
            return null;
        }
    }

    private View makeSwitch(String title, String summary, final String key, boolean def) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(16));

        Switch toggle = new Switch(this);
        toggle.setText(title);
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        toggle.setChecked(prefs.getBoolean(key, def));
        toggle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean checked) {
                prefs.edit().putBoolean(key, checked).apply();
            }
        });

        TextView sub = new TextView(this);
        sub.setText(summary);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);

        row.addView(toggle);
        row.addView(sub);
        return row;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
