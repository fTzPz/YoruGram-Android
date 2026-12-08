package org.telegram.ui;

import java.util.EnumSet;

import org.telegram.ui.AriGuardLink.Warning;

public final class AriGuardLinkTest {
    public static void main(String[] args) {
        expect("example.org", "example.org", EnumSet.noneOf(Warning.class));
        expect("http://user@example.org/path", "example.org", EnumSet.of(Warning.HTTP, Warning.USER_INFO));
        expect("https://192.0.2.10/login", "192.0.2.10", EnumSet.of(Warning.IP_ADDRESS));
        expect("https://[2001:db8::1]:443/", "[2001:db8::1]", EnumSet.of(Warning.IP_ADDRESS));
        expect("https://xn--e1afmkfd.example", "xn--e1afmkfd.example", EnumSet.of(Warning.INTERNATIONAL_DOMAIN));
        expect("https://router/", "router", EnumSet.of(Warning.SINGLE_LABEL));
        expect("https://router./", "router.", EnumSet.of(Warning.SINGLE_LABEL));
        expect("https://ROUTER./", "router.", EnumSet.of(Warning.SINGLE_LABEL));
        expect("https://a.example\\@b.example", "", EnumSet.of(Warning.INVALID));
        expect("ftp://example.org", "", EnumSet.of(Warning.INVALID));
        expect("https://example.org:90000", "", EnumSet.of(Warning.INVALID));
        expect("https://example.org/a\u202Eb", "", EnumSet.of(Warning.INVALID));
        expect("https://bit.ly/test", "bit.ly", EnumSet.of(Warning.SHORTENED_URL));
        expect("https://BIT.LY./test", "bit.ly.", EnumSet.of(Warning.SHORTENED_URL));
        expect("https://bit.ly.example.org/test", "bit.ly.example.org", EnumSet.noneOf(Warning.class));
        expect("https://example.org:8443/", "example.org", EnumSet.of(Warning.NONSTANDARD_PORT));
        expect("https://example.org:443/", "example.org", EnumSet.noneOf(Warning.class));
        expect("http://example.org:80/", "example.org", EnumSet.of(Warning.HTTP));
        expect("https://2130706433/", "2130706433", EnumSet.of(Warning.IP_ADDRESS));
        expect("https://0x7f000001/", "0x7f000001", EnumSet.of(Warning.IP_ADDRESS));
        expect("https://t.co:8443/", "t.co", EnumSet.of(Warning.SHORTENED_URL, Warning.NONSTANDARD_PORT));
        expect(null, "", EnumSet.of(Warning.INVALID));
        System.out.println("22 offline link inspections passed");
    }

    private static void expect(String address, String host, EnumSet<Warning> warnings) {
        AriGuardLink.Result result = AriGuardLink.inspect(address);
        if (!result.host.equals(host) || !result.warnings.equals(warnings)) {
            throw new AssertionError("Unexpected inspection for a test address");
        }
    }
}
