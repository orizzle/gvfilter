package dev.gvfilter;

/** Preference keys shared between the app UI and the hook running inside Google Voice. */
public final class Prefs {
    public static final String PACKAGE = "dev.gvfilter";
    public static final String FILE = "settings";

    /** Master switch. */
    public static final String ENABLED = "enabled";
    public static final boolean ENABLED_DEFAULT = true;

    /** Reject callers with no caller ID at all. */
    public static final String REJECT_WITHHELD = "reject_withheld";
    public static final boolean REJECT_WITHHELD_DEFAULT = true;

    /**
     * Also allow numbers present in the system call log, not just contacts.
     * Best-effort: depends on Google Voice writing its calls to the system log and on the app
     * holding READ_CALL_LOG. If either is untrue the lookup is skipped rather than failing.
     */
    public static final String ALLOW_CALL_HISTORY = "allow_call_history";
    public static final boolean ALLOW_CALL_HISTORY_DEFAULT = false;

    /** Defer Google Voice's placeholder "preparing for a call" notification. */
    public static final String HIDE_PREPARING = "hide_preparing";
    public static final boolean HIDE_PREPARING_DEFAULT = true;

    private Prefs() {
    }
}
