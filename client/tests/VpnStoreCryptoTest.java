package app.arigram.vpn;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/** Host cryptography checks. The Android Keystore provider itself requires a device. */
public final class VpnStoreCryptoTest {
    private static void reject(SecretKey key, byte[] ciphertext) throws GeneralSecurityException {
        try {
            VpnSubscriptionStore.open(key, ciphertext);
        } catch (GeneralSecurityException expected) {
            return;
        }
        throw new AssertionError("Accepted invalid encrypted subscription");
    }

    public static void main(String[] args) throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey key = generator.generateKey();
        byte[] fixture = "https://account.example.com/v1/vpn/sub/fake-fixture".getBytes(StandardCharsets.US_ASCII);
        byte[] first = VpnSubscriptionStore.seal(key, fixture);
        byte[] second = VpnSubscriptionStore.seal(key, fixture);
        if (Arrays.equals(first, second)) throw new AssertionError("Encryption reused its IV");
        if (!Arrays.equals(fixture, VpnSubscriptionStore.open(key, first))) throw new AssertionError("Round-trip failed");
        if (new String(first, StandardCharsets.ISO_8859_1).contains("fake-fixture")) throw new AssertionError("Plaintext payload");
        reject(generator.generateKey(), first);
        byte[] altered = first.clone();
        altered[altered.length - 1] ^= 1;
        reject(key, altered);
        reject(key, Arrays.copyOf(first, first.length - 1));
        byte[] unknownVersion = first.clone();
        unknownVersion[6]++;
        reject(key, unknownVersion);
        reject(key, new byte[SavedVpnSubscription.MAX_BYTES + 128]);
        System.out.println("AriVPN encrypted subscription: 8 JVM checks passed (Android Keystore runtime not exercised).");
    }
}
