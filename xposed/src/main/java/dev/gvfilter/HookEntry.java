package dev.gvfilter;

import android.app.Notification;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccountHandle;
import android.util.Log;

import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * Rejects incoming Google Voice calls from numbers that are not in the user's contacts.
 *
 * Google Voice receives VoIP calls through a self-managed telecom ConnectionService. Because it is
 * self-managed, these calls are invisible to CallScreeningService -- the platform only routes calls
 * owned by the default dialer through the screening role. Hooking the connection service directly
 * is the only way to filter them.
 */
public class HookEntry implements IXposedHookLoadPackage {

    private static final String TAG = "GVContactsOnly";
    private static final String GOOGLE_VOICE = "com.google.android.apps.googlevoice";

    /**
     * Known implementation, current as of Google Voice 2026.08.02. Unlike the framework signature
     * we match on below, this name is app code and Google could rename or obfuscate it -- hence the
     * runtime fallback in {@link #installDiscoveryFallback}.
     */
    /** Channel Google Voice uses for its pre-call placeholder foreground service. */
    private static final String PREPARING_CALL_CHANNEL = "ONGOING_CALL";

    /** Log every foreground-service notification. Useful when Voice changes its channels. */
    private static final boolean DEBUG_NOTIFICATIONS = false;

    private static final String KNOWN_CONNECTION_SERVICE =
            "com.google.android.apps.voice.voip.telephony.connectionservice.selfmanaged.VoipConnectionService";

    private final Set<String> hookedClasses = new HashSet<>();
    private XSharedPreferences prefs;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        // Self-check: force SettingsActivity.isModuleActive() to return true, so the app can tell
        // the user whether LSPosed actually loaded this module.
        if (Prefs.PACKAGE.equals(lpparam.packageName)) {
            XposedHelpers.findAndHookMethod(
                    SettingsActivity.class.getName(), lpparam.classLoader, "isModuleActive",
                    XC_MethodReplacement.returnConstant(true));
            return;
        }

        if (!GOOGLE_VOICE.equals(lpparam.packageName)) return;

        prefs = new XSharedPreferences(Prefs.PACKAGE, Prefs.FILE);
        prefs.makeWorldReadable();

        Class<?> known = XposedHelpers.findClassIfExists(KNOWN_CONNECTION_SERVICE, lpparam.classLoader);
        if (known != null) {
            hookConnectionService(known);
        } else {
            log("known ConnectionService not found -- relying on runtime discovery");
        }

        installDiscoveryFallback();
        installCallNotificationHook();
    }

    /**
     * Suppresses the transient status-bar icon that appears for calls we are about to reject.
     *
     * Google Voice posts a placeholder foreground-service notification ("Voice is preparing for an
     * internet call", channel ONGOING_CALL_V2) roughly 1.8s BEFORE telecom asks us whether to accept
     * the call. That notification is what puts the call icon in the status bar, and it carries no
     * caller information at all -- so there is nothing to filter on at that point.
     *
     * It is, however, identical for every call. So rather than decide, we defer: Android lets a
     * foreground service ask for its notification to be withheld for up to 10 seconds. A rejected
     * call resolves in under two, so the icon never appears. A call we allow gets its real
     * INCOMING_CALL notification moments later, which is a separate notification and rings normally.
     */
    private void installCallNotificationHook() {
        try {
            XposedBridge.hookAllMethods(Service.class, "startForeground", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        for (int i = 0; i < param.args.length; i++) {
                            if (!(param.args[i] instanceof Notification)) continue;
                            Notification n = (Notification) param.args[i];
                            String channel = n.getChannelId();

                            if (DEBUG_NOTIFICATIONS) {
                                Bundle extras = n.extras;
                                log("FGS notification"
                                        + " service=" + param.thisObject.getClass().getName()
                                        + " channel=" + channel
                                        + " category=" + n.category
                                        + " title=" + str(extras, Notification.EXTRA_TITLE)
                                        + " text=" + str(extras, Notification.EXTRA_TEXT));
                            }

                            if (channel == null || !channel.startsWith(PREPARING_CALL_CHANNEL)) continue;

                            prefs.reload();
                            if (!prefs.getBoolean(Prefs.ENABLED, Prefs.ENABLED_DEFAULT)) continue;
                            if (!prefs.getBoolean(Prefs.HIDE_PREPARING, Prefs.HIDE_PREPARING_DEFAULT)) continue;

                            param.args[i] = Notification.Builder
                                    .recoverBuilder((Context) param.thisObject, n)
                                    .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
                                    .build();
                            log("deferred placeholder call notification (" + channel + ")");
                        }
                    } catch (Throwable t) {
                        // Never let this break call handling -- the original notification stands.
                        log("notification hook error: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("could not install call notification hook: " + t);
        }
    }

    private static String str(Bundle extras, String key) {
        if (extras == null) return "null";
        CharSequence cs = extras.getCharSequence(key);
        return cs == null ? "null" : cs.toString();
    }

    /**
     * Safety net for a class rename.
     *
     * Xposed can only look classes up by name, so a rename would leave nothing to hook. Instead we
     * hook the constructor of the framework base class: any ConnectionService the app instantiates
     * announces itself, and we hook whatever concrete class turns up. The constructor necessarily
     * runs before any call is delivered, so this cannot miss a call it should have caught.
     */
    private void installDiscoveryFallback() {
        try {
            XposedBridge.hookAllConstructors(ConnectionService.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    hookConnectionService(param.thisObject.getClass());
                }
            });
        } catch (Throwable t) {
            log("could not install discovery fallback: " + t);
        }
    }

    /** Hooks onCreateIncomingConnection on the given class, at most once per class. */
    private void hookConnectionService(Class<?> cls) {
        if (!hookedClasses.add(cls.getName())) return; // already hooked
        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "onCreateIncomingConnection",
                    PhoneAccountHandle.class,
                    ConnectionRequest.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Connection rejection = maybeReject(
                                    (Context) param.thisObject,
                                    (ConnectionRequest) param.args[1]);
                            if (rejection != null) {
                                // Short-circuits the original method entirely.
                                param.setResult(rejection);
                            }
                        }
                    });
            log("hooked " + cls.getName());
        } catch (NoSuchMethodError e) {
            // A ConnectionService subclass that does not override the method: nothing to do.
            hookedClasses.remove(cls.getName());
        } catch (Throwable t) {
            log("failed to hook " + cls.getName() + ": " + t);
        }
    }

    /**
     * @return a failed Connection to reject the call, or null to let Google Voice handle it.
     */
    private Connection maybeReject(Context context, ConnectionRequest request) {
        try {
            prefs.reload();
            if (!prefs.getBoolean(Prefs.ENABLED, Prefs.ENABLED_DEFAULT)) return null;
            if (request == null) return null;

            Uri address = request.getAddress();
            // tel:+15551234567 -> "+15551234567"; sip:user@host -> "user@host"
            String number = address == null ? null : address.getSchemeSpecificPart();

            if (number == null || number.trim().isEmpty()) {
                boolean rejectWithheld =
                        prefs.getBoolean(Prefs.REJECT_WITHHELD, Prefs.REJECT_WITHHELD_DEFAULT);
                log("incoming call with no caller ID, reject=" + rejectWithheld);
                return rejectWithheld ? reject() : null;
            }

            if (isKnownContact(context, address, number)) {
                log("incoming call known=true");
                return null;
            }

            if (prefs.getBoolean(Prefs.ALLOW_CALL_HISTORY, Prefs.ALLOW_CALL_HISTORY_DEFAULT)
                    && isInCallHistory(context, number)) {
                log("incoming call known=false but present in call history, allowing");
                return null;
            }

            log("incoming call known=false");
            return reject();
        } catch (Throwable t) {
            // Fail open. A bug in this filter must never stop a call from ringing.
            log("filter error, allowing call: " + t);
            return null;
        }
    }

    private Connection reject() {
        // REJECTED is what a user-initiated decline sends, so Google Voice's server side applies its
        // normal unanswered-call handling (voicemail, for most accounts).
        return Connection.createFailedConnection(new DisconnectCause(DisconnectCause.REJECTED));
    }

    private boolean isKnownContact(Context context, Uri address, String number) {
        boolean sip = address != null && "sip".equalsIgnoreCase(address.getScheme());
        Uri base = sip
                ? ContactsContract.PhoneLookup.CONTENT_FILTER_URI.buildUpon()
                        .appendQueryParameter(ContactsContract.PhoneLookup.QUERY_PARAMETER_SIP_ADDRESS, "1")
                        .build()
                : ContactsContract.PhoneLookup.CONTENT_FILTER_URI;

        Uri uri = Uri.withAppendedPath(base, Uri.encode(number));

        // PhoneLookup does carrier-correct loose matching, so a contact stored as (555) 123-4567
        // still matches an incoming +1 555 123 4567.
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    uri, new String[]{ContactsContract.PhoneLookup._ID}, null, null, null);
            return cursor != null && cursor.getCount() > 0;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    /** Best-effort: returns false rather than throwing if the call log is unavailable. */
    private boolean isInCallHistory(Context context, String number) {
        Cursor cursor = null;
        try {
            ContentResolver resolver = context.getContentResolver();
            Uri uri = Uri.withAppendedPath(
                    CallLog.Calls.CONTENT_FILTER_URI, Uri.encode(number));
            cursor = resolver.query(uri, new String[]{CallLog.Calls._ID}, null, null, null);
            return cursor != null && cursor.getCount() > 0;
        } catch (Throwable t) {
            log("call history lookup unavailable: " + t);
            return false;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private void log(String message) {
        Log.i(TAG, message);
        // Also surfaces in LSPosed's per-module log viewer.
        XposedBridge.log(TAG + ": " + message);
    }
}
