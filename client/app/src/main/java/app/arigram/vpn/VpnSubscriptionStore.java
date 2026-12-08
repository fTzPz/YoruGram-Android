package app.arigram.vpn;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Accessed only by the main process on its serial worker. */
final class VpnSubscriptionStore {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final byte[] HEADER = {'A', 'R', 'I', 'V', 'P', 'N', 1};
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int OVERHEAD = HEADER.length + IV_BYTES + TAG_BYTES;

    private final Context context;
    private final String fileName, keyAlias;

    VpnSubscriptionStore(Context context) {
        this(context, "subscription.enc", "arivpn.subscription.v1");
    }

    static VpnSubscriptionStore nativeAccess(Context context) {
        return new VpnSubscriptionStore(context, "native-access.enc", "arivpn.native-access.v1");
    }

    private VpnSubscriptionStore(Context context, String fileName, String keyAlias) {
        this.context = context;
        this.fileName = fileName;
        this.keyAlias = keyAlias;
    }

    private AtomicFile file() throws IOException {
        File directory = context.getNoBackupFilesDir();
        if (directory == null) throw new IOException();
        return new AtomicFile(new File(directory, fileName));
    }

    SavedVpnSubscription load() throws IOException, GeneralSecurityException {
        byte[] payload = loadPayload();
        if (payload == null) return null;
        try {
            return SavedVpnSubscription.decode(payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    byte[] loadPayload() throws IOException, GeneralSecurityException {
        byte[] ciphertext = readFile(file());
        return ciphertext == null ? null : open(key(false), ciphertext);
    }

    void save(SavedVpnSubscription subscription) throws IOException, GeneralSecurityException {
        savePayload(subscription.encode());
    }

    /** Takes ownership of the supplied plaintext buffer. */
    void savePayload(byte[] payload) throws IOException, GeneralSecurityException {
        byte[] ciphertext;
        try {
            ciphertext = seal(key(true), payload);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
        AtomicFile file = file();
        FileOutputStream output = file.startWrite();
        try {
            output.write(ciphertext);
            output.getFD().sync();
        } catch (IOException | RuntimeException e) {
            file.failWrite(output);
            throw e;
        }
        file.finishWrite(output);
        // AtomicFile can log a failed final rename without throwing an exception.
        if (!Arrays.equals(ciphertext, readFile(file))) throw new IOException();
    }

    void remove() throws IOException, GeneralSecurityException {
        AtomicFile file = file();
        KeyStore keys = keys();
        keys.deleteEntry(keyAlias);
        file.delete();
    }

    private static byte[] readFile(AtomicFile file) throws IOException {
        try (FileInputStream stream = file.openRead(); DataInputStream input = new DataInputStream(stream)) {
            long length = stream.getChannel().size();
            if (length <= OVERHEAD || length > SavedVpnSubscription.MAX_BYTES + OVERHEAD) throw new IOException();
            byte[] ciphertext = new byte[(int) length];
            input.readFully(ciphertext);
            if (input.read() != -1) throw new IOException();
            return ciphertext;
        } catch (FileNotFoundException e) {
            if (file.getBaseFile().exists() || new File(file.getBaseFile().getPath() + ".bak").exists()) throw e;
            return null;
        }
    }

    private static KeyStore keys() throws IOException, GeneralSecurityException {
        KeyStore keys = KeyStore.getInstance(PROVIDER);
        keys.load(null);
        return keys;
    }

    private SecretKey key(boolean create) throws IOException, GeneralSecurityException {
        KeyStore keys = keys();
        if (keys.containsAlias(keyAlias)) return (SecretKey) keys.getKey(keyAlias, null);
        if (!create) throw new GeneralSecurityException();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    static byte[] seal(SecretKey key, byte[] payload) throws GeneralSecurityException {
        if (payload.length == 0 || payload.length > SavedVpnSubscription.MAX_BYTES) throw new GeneralSecurityException();
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv.length != IV_BYTES) throw new GeneralSecurityException();
        cipher.updateAAD(HEADER);
        byte[] encrypted = cipher.doFinal(payload);
        byte[] ciphertext = Arrays.copyOf(HEADER, HEADER.length + IV_BYTES + encrypted.length);
        System.arraycopy(iv, 0, ciphertext, HEADER.length, IV_BYTES);
        System.arraycopy(encrypted, 0, ciphertext, HEADER.length + IV_BYTES, encrypted.length);
        return ciphertext;
    }

    static byte[] open(SecretKey key, byte[] ciphertext) throws GeneralSecurityException {
        if (ciphertext.length <= OVERHEAD || ciphertext.length > SavedVpnSubscription.MAX_BYTES + OVERHEAD
                || !Arrays.equals(HEADER, Arrays.copyOf(ciphertext, HEADER.length))) throw new GeneralSecurityException();
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * 8, ciphertext, HEADER.length, IV_BYTES));
        cipher.updateAAD(HEADER);
        return cipher.doFinal(ciphertext, HEADER.length + IV_BYTES, ciphertext.length - HEADER.length - IV_BYTES);
    }
}
