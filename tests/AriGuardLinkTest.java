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
        expect("https://a.example\\@b.example", "", EnumSet.of(Warning.INVALID));
        expect("ftp://example.org", "", EnumSet.of(Warning.INVALID));
        expect("https://example.org:90000", "", EnumSet.of(Warning.INVALID));
        expect("https://example.org/a\u202Eb", "", EnumSet.of(Warning.INVALID));
        System.out.println("10 offline link inspections passed");
    }

    private static void expect(String address, String host, EnumSet<Warning> warnings) {
        AriGuardLink.Result result = AriGuardLink.inspect(address);
        if (!result.host.equals(host) || !result.warnings.equals(warnings)) {
            throw new AssertionError("Unexpected inspection for a test address");
        }
    }
}
