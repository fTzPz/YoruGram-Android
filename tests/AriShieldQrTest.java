package org.telegram.ui;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;

import javax.imageio.ImageIO;

final class AriShieldQrTest {
    private static int checked;

    public static void main(String[] args) throws Exception {
        expect(AriShieldQr.Kind.LINK, "https://example.org/help");
        expect(AriShieldQr.Kind.AUTHENTICATION, "https://example.org/%6cogin");
        expect(AriShieldQr.Kind.AUTHENTICATION, "https://discord.com/oauth2/authorize");
        expect(AriShieldQr.Kind.AUTHENTICATION, "tg://login?token=synthetic");
        expect(AriShieldQr.Kind.AUTHENTICATION, "discord:remote-auth/example?value=synthetic");
        expect(AriShieldQr.Kind.CUSTOM_SCHEME, "tg://resolve?domain=example");
        expect(AriShieldQr.Kind.ONE_TIME_SECRET, "otpauth://totp/Test?secret=synthetic");
        expect(AriShieldQr.Kind.ONE_TIME_SECRET, "otpauth-migration://offline?data=synthetic");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "WIFI:S:Example;P:synthetic;;");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "BEGIN:VCARD\r\nFN:Example\r\nEND:VCARD");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nEND:VEVENT\r\nEND:VCALENDAR");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "dpp:K:sample;;");
        expect(AriShieldQr.Kind.INVALID, "https://example.org/a%0d%0ab");
        expect(AriShieldQr.Kind.INVALID, "https://example.org/%E2%80%8Blogin");
        expect(AriShieldQr.Kind.INVALID, "https://example.org/%00a");
        expect(AriShieldQr.Kind.AUTHENTICATION, "https://example.org/sso%2Flogin");
        expect(AriShieldQr.Kind.LINK, "https://example.org/hello%20world");
        expect(AriShieldQr.Kind.AUTHENTICATION, "https://example.org/#/login?to=home");
        expect(AriShieldQr.Kind.LINK, "https://example.org/#login-tips");
        expect(AriShieldQr.Kind.INVALID, "https://example.org/?q=%00");
        expect(AriShieldQr.Kind.INVALID, "tg://login?data=%E2%80%8B");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "vless://test@example.org");
        expect(AriShieldQr.Kind.PRIVATE_DATA, "ss://sample");
        for (boolean invert : new boolean[]{true,false}) {
            int n=300;
            int[] two=new int[n*n*2];
            for (int i=0;i<2;i++) {
                BitMatrix matrix=new QRCodeWriter().encode(i==0?"normal":"tg://login",BarcodeFormat.QR_CODE,n,n);
                for (int y=0;y<n;y++) for (int x=0;x<n;x++) {
                    two[y*2*n+i*n+x]=matrix.get(x,y)!=(invert && i==1)?0xff000000:0xffffffff;
                }
            }
            require(AriShieldQr.inspectPixels(2*n,n,two).kind==AriShieldQr.Kind.MULTIPLE,"ambiguous QR");
        }
        checkCamera(false);
        checkCamera(true);
        PlanarYUVLuminanceSource blankFrame =
                new PlanarYUVLuminanceSource(new byte[64 * 64], 64, 64, 0, 0, 64, 64, false);
        require(AriShieldQr.decode(blankFrame, false) == null, "empty camera frame");
        expect(AriShieldQr.Kind.UNSAFE_SCHEME, "javascript:void(0)");
        expect(AriShieldQr.Kind.UNSAFE_SCHEME, "content://example/private");
        expect(AriShieldQr.Kind.INVALID, "https://");
        expect(AriShieldQr.Kind.INVALID, "https:443");
        expect(AriShieldQr.Kind.INVALID, "http:80");
        expect(AriShieldQr.Kind.INVALID, "https://example.org/\nlogin");
        expect(AriShieldQr.Kind.INVALID, "https://exa\u200bmple.org");
        expect(AriShieldQr.Kind.INVALID, "x".repeat(4001));
        expect(AriShieldQr.Kind.INVALID, null);
        expect(AriShieldQr.Kind.TEXT, "Перешли код из Telegram");
        require(AriShieldQr.inspect("Перешли код из Telegram").message.signals
                .contains(AriGuardMessage.Signal.CREDENTIAL_REQUEST), "Russian text warning");
        require(AriShieldQr.inspect("//example.org/path").linkWarnings
                .contains(AriGuardLink.Warning.HTTP), "protocol-relative URL warning");
        require(AriShieldQr.inspect("https://example.org@other.example:8443/path").linkWarnings
                .containsAll(Arrays.asList(AriGuardLink.Warning.USER_INFO, AriGuardLink.Warning.NONSTANDARD_PORT)),
                "multiple URL warnings");
        checkQr("https://example.org/%6cogin", AriShieldQr.Kind.AUTHENTICATION, false, false);
        checkQr("WIFI:S:Example;P:synthetic;;", AriShieldQr.Kind.PRIVATE_DATA, true, false);
        checkQr("Перешли код из Telegram", AriShieldQr.Kind.TEXT, false, true);
        checkQr("https:443", AriShieldQr.Kind.INVALID, false, false);

        int[] blank = new int[320 * 240];
        Arrays.fill(blank, 0xffffffff);
        require(AriShieldQr.inspectPixels(320, 240, blank).kind == AriShieldQr.Kind.NO_QR, "blank image");
        require(AriShieldQr.inspectPixels(320, 240, new int[4]).kind == AriShieldQr.Kind.UNREADABLE,
                "wrong pixel array size");
        require(AriShieldQr.inspectPixels(1601, 1, new int[1601]).kind == AriShieldQr.Kind.UNREADABLE,
                "decoded image dimension limit");
        require(AriShieldQr.sampleSize(1200, 900) == 1, "preserve small image");
        require(AriShieldQr.sampleSize(3201, 420) == 4, "bound rounded-up sampled width");
        System.out.println("AriShield QR: " + checked + " checks passed");
    }

    private static void expect(AriShieldQr.Kind kind, String payload) {
        AriShieldQr.Result result = AriShieldQr.inspect(payload);
        require(result.kind == kind, "QR payload class " + kind + " (got " + result.kind + ")");
    }

    private static void checkQr(String text, AriShieldQr.Kind kind, boolean inverted, boolean rotate) throws Exception {
        int size = 280;
        BitMatrix code = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
                Collections.singletonMap(EncodeHintType.CHARACTER_SET, "UTF-8"));
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean dark = code.get(x, y) != inverted;
                image.setRGB(rotate ? size - 1 - y : x, rotate ? x : y, dark ? 0xff000000 : 0xffffffff);
            }
        }
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        ImageIO.write(image, "png", stream);
        BufferedImage png = ImageIO.read(new ByteArrayInputStream(stream.toByteArray()));
        AriShieldQr.Result result = AriShieldQr.inspectPixels(size, size,
                png.getRGB(0, 0, size, size, null, 0, size));
        require(result.kind == kind, "decoded QR class " + kind + " (got " + result.kind + ")");
    }

    private static void checkCamera(boolean inverted) throws Exception {
        int size = 280, stride = size + 16;
        byte[] frame = new byte[stride * stride];
        BitMatrix code = new QRCodeWriter().encode("https://example.org/login", BarcodeFormat.QR_CODE, size, size);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                frame[(y + 8) * stride + x + 8] = (byte) ((code.get(x, y) != inverted) ? 0 : 255);
            }
        }
        PlanarYUVLuminanceSource cropped =
                new PlanarYUVLuminanceSource(frame, stride, stride, 8, 8, size, size, false);
        com.google.zxing.Result decoded = AriShieldQr.decode(cropped, false);
        require(decoded != null, "cropped camera frame, inverted=" + inverted);
        expect(AriShieldQr.Kind.AUTHENTICATION, decoded.getText());
    }

    private static void require(boolean passed, String check) {
        if (!passed) {
            throw new AssertionError(check);
        }
        checked++;
    }
}
