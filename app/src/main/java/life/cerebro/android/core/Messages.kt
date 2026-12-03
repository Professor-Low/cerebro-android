package life.cerebro.android.core

/** User-facing copy for failures, kept in one place so screens stay consistent (mirrors iOS `Messages`). */
object Messages {
    /** "phone" or "tablet", so the copy names the device it's running on. Set once at startup. */
    @Volatile
    var device: String = "phone"

    val notAllowed: String get() = "Your computer didn't allow this $device. Scan a new code to try again."
    val tailscaleHint: String get() =
        "Cerebro is reached through your tailnet. Open Tailscale on this $device, check that it says Connected, then try again."
    const val NO_REPLY = "Your computer didn't reply in time. If it shows this device waiting for approval, click Allow there. " +
        "Otherwise tap New code on your computer and scan again."
    const val CODE_ALREADY_USED = "This code was already used. Your computer probably saved the pairing before its reply got lost. " +
        "Tap New code on your computer and scan again."

    fun unreachable(kind: Unreachable, host: String): String = when (kind) {
        Unreachable.CLEARTEXT_BLOCKED -> "Android blocked a plain-HTTP connection to $host. Use the tailnet address from the QR code."
        Unreachable.SECURE_CONNECTION_FAILED -> "Couldn't open a secure connection to $host."
        else -> "$host didn't answer."
    }

    fun connect(error: Throwable, host: String): String = when (error) {
        is CerebroApiException.NetworkFailure -> unreachable(error.kind, host)
        is CerebroApiException.ApprovalPending -> "$host hasn't allowed this $device yet. Click Allow on your computer."
        is CerebroApiException.Http -> when {
            error.status == 404 -> "$host doesn't support Remote Access yet. Update Cerebro on your computer."
            error.status == 403 && error.error == "tailnet_only" ->
                "$host only answers devices on your tailnet. Turn on Tailscale on this $device and try again."
            else -> "$host answered with an error (HTTP ${error.status})."
        }
        is CerebroApiException.InvalidResponse -> "$host sent a response this app doesn't understand."
        else -> "Something went wrong talking to $host."
    }

    /** A `/pair` that timed out or couldn't connect may still have landed on the computer, spending the code. */
    fun isNoReply(error: Throwable): Boolean =
        error is CerebroApiException.NetworkFailure && (error.kind == Unreachable.TIMED_OUT || error.kind == Unreachable.CANNOT_CONNECT)

    /** [afterNoReply]: an earlier `/pair` this session got no reply, so a 401 now most likely means that one went through. */
    fun pairing(error: Throwable, host: String, afterNoReply: Boolean = false): String {
        if (isNoReply(error)) return NO_REPLY
        return when {
            error is CerebroApiException.Unauthorized && afterNoReply -> CODE_ALREADY_USED
            error is CerebroApiException.Unauthorized ->
                "This code has expired or was already used. Tap New code on your computer and scan again."
            error is CerebroApiException.Http && error.status == 429 -> "Too many attempts. Wait a minute, then try again."
            error is CerebroApiException.NetworkFailure -> unreachable(error.kind, host) + " Is Tailscale on?"
            else -> connect(error, host)
        }
    }

    fun parse(error: PairingLink.ParseError): String = when (error) {
        PairingLink.ParseError.NotCerebroLink -> "That isn't a Cerebro pairing code."
        is PairingLink.ParseError.UnsupportedVersion -> "This pairing code is from a newer Cerebro. Update the app."
        PairingLink.ParseError.MissingServerUrl -> "Enter your server's address."
        PairingLink.ParseError.InvalidServerUrl -> "That server address isn't valid."
        PairingLink.ParseError.MissingToken -> "Paste the pairing code shown under the QR code."
        PairingLink.ParseError.InvalidToken -> "That pairing code is damaged. Make a new code on your computer and scan again."
    }
}
