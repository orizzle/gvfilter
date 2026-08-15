package app.revanced.patches.googlevoice

import app.revanced.patcher.extensions.ExternalLabel
import app.revanced.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.revanced.patcher.extensions.InstructionExtensions.getInstruction
import app.revanced.patcher.fingerprint
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch

private const val EXTENSION_CLASS =
    "Lapp/revanced/extension/googlevoice/ContactsOnlyFilter;"

/**
 * Google Voice receives VoIP calls through:
 *   com.google.android.apps.voice.voip.telephony.connectionservice.selfmanaged.VoipConnectionService
 *     extends android.telecom.ConnectionService
 *
 * We deliberately do NOT fingerprint on that class name. We match only on the framework signature,
 * which the platform invokes virtually through the ConnectionService base class and which R8
 * therefore cannot rename or reshape. Verified against build 2026.08.02.957849178: exactly one
 * method in the entire APK matches this name + parameter types + return type.
 *
 * Access flags are intentionally not constrained. The method is currently `public final`, and
 * pinning that would break if Google ever drops `final`. The signature alone is already unique.
 */
internal val onCreateIncomingConnectionFingerprint = fingerprint {
    returns("Landroid/telecom/Connection;")
    parameters(
        "Landroid/telecom/PhoneAccountHandle;",
        "Landroid/telecom/ConnectionRequest;",
    )
    // FingerprintBuilder has no name() matcher, so the name goes through custom.
    custom { method, _ -> method.name == "onCreateIncomingConnection" }
}

val contactsOnlyCallsPatch = bytecodePatch(
    name = "Contacts-only calls",
    description = "Rejects incoming Google Voice calls from numbers that are not in your contacts.",
) {
    compatibleWith("com.google.android.apps.googlevoice" to setOf("2026.08.02.957849178"))

    extendWith("extensions/googlevoice-contacts-only.rve")

    apply {
        val method = onCreateIncomingConnectionFingerprint.method

        val implementation = method.implementation
            ?: throw PatchException("onCreateIncomingConnection has no implementation")

        // Register safety.
        //
        // Parameters live in the TOP registers of the frame: for register count R and P parameter
        // registers (including `this`), they occupy R-P .. R-1. That has one important consequence
        // -- you cannot simply grow registerCount to make room. Growing R moves where the incoming
        // parameters land, while the already-decoded original instructions keep referring to their
        // old absolute register numbers, which would silently repoint every `this`/parameter access
        // in the method body at garbage.
        //
        // So instead of allocating, we borrow. At instruction index 0 no local is live yet, so any
        // local register is free scratch. This build has `.locals 7`, giving v0..v6, and the
        // original body assigns v0 before it ever reads it. v0 it is.
        val parameterRegisters = method.parameters.size + 1 // +1 for `this`
        val locals = implementation.registerCount - parameterRegisters
        if (locals < 1) {
            // Fail loudly rather than corrupt the method. Handling this would mean rewriting every
            // parameter reference in the body, which is not worth it unless it actually happens.
            throw PatchException(
                "onCreateIncomingConnection has no local registers to borrow " +
                    "(registerCount=${implementation.registerCount}, params=$parameterRegisters)",
            )
        }

        method.addInstructionsWithLabels(
            0,
            """
                invoke-static { p0, p2 }, $EXTENSION_CLASS->maybeReject(Landroid/content/Context;Landroid/telecom/ConnectionRequest;)Landroid/telecom/Connection;
                move-result-object v0
                if-eqz v0, :allow
                return-object v0
            """,
            // p0 is the ConnectionService, which is itself a Context -- passed straight through.
            // p2 is the ConnectionRequest carrying the caller's address.
            // A null result means "not filtered": fall through to the untouched original body.
            ExternalLabel("allow", method.getInstruction(0)),
        )
    }
}
