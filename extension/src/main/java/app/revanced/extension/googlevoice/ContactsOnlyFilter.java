package app.revanced.extension.googlevoice;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.DisconnectCause;
import android.util.Log;

/**
 * Runtime half of the "contacts-only calls" patch.
 *
 * Compiled to DEX and merged into the APK as an extension; the bytecode patch injects a call to
 * {@link #maybeReject} at the head of Google Voice's ConnectionService.onCreateIncomingConnection.
 */
public final class ContactsOnlyFilter {
    private static final String TAG = "GVContactsOnly";

    /** Reject callers whose number is withheld entirely (no caller ID). */
    private static final boolean REJECT_WITHHELD = true;

    private ContactsOnlyFilter() {
    }

    /**
     * @return a failed Connection to reject the call, or null to let Google Voice handle it normally.
     */
    public static Connection maybeReject(Context context, ConnectionRequest request) {
        try {
            if (request == null) return null;

            Uri address = request.getAddress();
            // tel:+15551234567 -> "+15551234567"; sip:user@host -> "user@host"
            String number = address == null ? null : address.getSchemeSpecificPart();

            if (number == null || number.trim().isEmpty()) {
                Log.i(TAG, "incoming call with no caller ID");
                return REJECT_WITHHELD ? reject() : null;
            }

            boolean known = isKnownContact(context, address, number);
            Log.i(TAG, "incoming call known=" + known);
            return known ? null : reject();
        } catch (Throwable t) {
            // Fail open. A bug in this filter must never stop a call from ringing.
            Log.e(TAG, "filter error, allowing call", t);
            return null;
        }
    }

    private static Connection reject() {
        // REJECTED is what a user-initiated decline sends. Google Voice's server side then applies
        // its normal unanswered-call handling, which for most accounts means voicemail.
        // Swap to DisconnectCause.BUSY if you would rather the caller hear a busy signal.
        return Connection.createFailedConnection(new DisconnectCause(DisconnectCause.REJECTED));
    }

    private static boolean isKnownContact(Context context, Uri address, String number) {
        // SIP addresses live in a different lookup table than phone numbers.
        boolean sip = address != null && "sip".equalsIgnoreCase(address.getScheme());
        Uri base = sip
                ? ContactsContract.PhoneLookup.CONTENT_FILTER_URI.buildUpon()
                        .appendQueryParameter(ContactsContract.PhoneLookup.QUERY_PARAMETER_SIP_ADDRESS, "1")
                        .build()
                : ContactsContract.PhoneLookup.CONTENT_FILTER_URI;

        Uri uri = Uri.withAppendedPath(base, Uri.encode(number));

        // PhoneLookup does the carrier-correct loose number comparison for us, so a contact stored
        // as (555) 123-4567 still matches an incoming +1 555 123 4567.
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    uri,
                    new String[]{ContactsContract.PhoneLookup._ID},
                    null, null, null);
            return cursor != null && cursor.getCount() > 0;
        } finally {
            if (cursor != null) cursor.close();
        }
    }
}
