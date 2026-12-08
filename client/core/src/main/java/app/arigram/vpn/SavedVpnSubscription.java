package app.arigram.vpn;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Payload for the encrypted store. Managed profiles are fetched again after process restart. */
final class SavedVpnSubscription {
    static final int MAX_BYTES = VpnSubscription.MAX_BYTES + 128;
    private static final int LOCAL = 1;
    private static final int HTTPS = 2;

    final VpnSubscription local;
    final VpnSubscriptionSource source;
    final String selectedId;
    final long updatedAt;

    SavedVpnSubscription(VpnSubscription value, VpnSubscriptionSource source, String selectedId, long updatedAt) {
        this.local = source == null ? value : null;
        this.source = source;
        this.selectedId = selectedId;
        this.updatedAt = updatedAt;
    }

    byte[] encode() throws IOException {
        byte[] document = (source == null ? local.validatedDocument : source.addressForEncryptedStorage())
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream(document.length + 64);
        try (DataOutputStream output = new DataOutputStream(encoded)) {
            output.writeByte(source == null ? LOCAL : HTTPS);
            output.writeLong(updatedAt);
            output.writeUTF(selectedId);
            output.write(document);
        } finally {
            Arrays.fill(document, (byte) 0);
        }
        return encoded.toByteArray();
    }

    static SavedVpnSubscription decode(byte[] payload) throws IOException {
        if (payload.length > MAX_BYTES) throw new IOException();
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int kind = input.readUnsignedByte();
            long updatedAt = input.readLong();
            String selectedId = input.readUTF();
            if (updatedAt < 0 || !selectedId.matches("[a-z0-9][a-z0-9-]{0,31}")) throw new IOException();
            if (kind == HTTPS && input.available() <= 2048) {
                byte[] address = new byte[input.available()];
                try {
                    input.readFully(address);
                    return new SavedVpnSubscription(null,
                            VpnSubscriptionSource.parse(new String(address, StandardCharsets.US_ASCII)), selectedId, updatedAt);
                } finally {
                    Arrays.fill(address, (byte) 0);
                }
            }
            if (kind == LOCAL) {
                VpnSubscription parsed = VpnSubscription.read(input);
                if (parsed.find(selectedId) != null) return new SavedVpnSubscription(parsed, null, selectedId, updatedAt);
            }
            throw new IOException();
        }
    }
}
