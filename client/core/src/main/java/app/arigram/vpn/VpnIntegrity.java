package app.arigram.vpn;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

final class VpnIntegrity {
    private VpnIntegrity() { }

    static String sha256(InputStream input) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                size += count;
                if (size > 512L * 1024 * 1024) throw new IOException();
                digest.update(buffer, 0, count);
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) hex.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) { throw new IOException(); }
    }

    static boolean trustedSigner(String expected, List<String> installedSigners) {
        return expected != null && expected.matches("[a-f0-9]{64}") && installedSigners != null
                && installedSigners.size() == 1 && expected.equals(installedSigners.get(0));
    }
}
