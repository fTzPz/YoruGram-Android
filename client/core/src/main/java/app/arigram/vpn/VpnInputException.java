package app.arigram.vpn;

import java.io.IOException;

/** Safe, fixed error codes. Never retain a subscription URL or parser exception. */
public final class VpnInputException extends IOException {
    public enum Code {
        INVALID_INPUT, INPUT_TOO_LARGE, SOURCE_NOT_ALLOWED, FETCH_FAILED,
        SUBSCRIPTION_UNAVAILABLE, NODES_PENDING, EXPIRED, ENGINE_UNAVAILABLE, ROUTING_UNAVAILABLE
    }

    public final Code code;

    public VpnInputException(Code code) {
        super(code.name());
        this.code = code;
    }
}
