package com.aryan.dakiya.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aryan.dakiya.common.BadRequestException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** No internet needed: a fake resolver answers DNS questions. */
class UrlGuardTest {

    static HostResolver fakeDns(Map<String, String> table) {
        return host -> {
            String ip = table.get(host);
            if (ip != null) {
                return new InetAddress[] {InetAddress.getByName(ip)};
            }
            if (host.matches("[0-9.]+") || host.contains(":")) {
                return InetAddress.getAllByName(host); // IP literal: parsed, no DNS lookup
            }
            throw new UnknownHostException(host);
        };
    }

    final UrlGuard production = new UrlGuard(false, Set.of(), fakeDns(Map.of(
            "example.com", "93.184.216.34",
            "internal.example.com", "10.1.2.3",
            "localhost", "127.0.0.1")));

    @ParameterizedTest
    @ValueSource(strings = {
            "https://localhost/hook",
            "https://127.0.0.1/hook",
            "https://10.0.0.1/hook",
            "https://172.16.0.1/hook",
            "https://192.168.1.1/hook",
            "https://169.254.169.254/latest/meta-data",
            "https://0.0.0.0/hook",
            "https://100.64.0.1/hook",
            "https://[::1]/hook",
            "https://[fc00::1]/hook",
            "https://[::ffff:127.0.0.1]/hook",
            "https://[::ffff:a9fe:a9fe]/hook",
            "https://[64:ff9b::7f00:1]/hook",
            "https://224.0.0.1/hook",
            "ftp://example.com/hook",
            "https://user:pass@example.com/hook",
            "https://internal.example.com/hook",
            "https://does-not-exist.example/hook",
            "http://example.com/hook"
    })
    void refusesUnsafeUrls(String url) {
        assertThatThrownBy(() -> production.checkForRegistration(url)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void allowsAPublicHttpsAddress() {
        assertThatCode(() -> production.checkForRegistration("https://example.com/hook")).doesNotThrowAnyException();
        assertThatCode(() -> production.checkForRegistration("https://93.184.216.34/hook")).doesNotThrowAnyException();
    }

    @Test
    void plainHttpOnlyWhenAllowed() {
        UrlGuard development = new UrlGuard(true, Set.of(), fakeDns(Map.of("example.com", "93.184.216.34")));
        assertThatCode(() -> development.checkForRegistration("http://example.com/hook")).doesNotThrowAnyException();
    }

    @Test
    void developmentExceptionsAreAllowed() {
        UrlGuard development = new UrlGuard(true, Set.of("receiver-sim", "localhost"), fakeDns(Map.of()));
        assertThatCode(() -> development.checkForRegistration("http://receiver-sim:9090/hook")).doesNotThrowAnyException();
        assertThatCode(() -> development.checkForRegistration("http://localhost:9090/hook")).doesNotThrowAnyException();
        assertThatThrownBy(() -> development.checkForRegistration("http://127.0.0.1:9090/hook"))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void aHostIsRefusedIfAnyOfItsAddressesIsUnsafe() {
        UrlGuard guard = new UrlGuard(false, Set.of(), host -> new InetAddress[] {
                InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1")});
        assertThatThrownBy(() -> guard.checkForRegistration("https://mixed.example/hook"))
                .isInstanceOf(BadRequestException.class);
    }
}
