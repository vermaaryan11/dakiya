package com.aryan.dakiya;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A tiny webhook receiver for tests, built on the JDK's own HTTP server.
 * Can reply with any status, be slow, redirect, drip bytes slowly or send a huge reply.
 */
public final class TestReceiver implements AutoCloseable {

    public enum Behaviour { NORMAL, SLOW_DRIP, HUGE_REPLY }

    public record Received(String path, Map<String, String> headers, String body) {
        public String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    private final HttpServer server;
    private final ConcurrentLinkedQueue<Received> received = new ConcurrentLinkedQueue<>();
    private volatile int status = 200;
    private volatile long delayMs = 0;
    private volatile String location = null;
    private volatile Behaviour behaviour = Behaviour.NORMAL;
    private final AtomicInteger failuresLeft = new AtomicInteger(0);
    private volatile int failureStatus = 503;

    private TestReceiver() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public static TestReceiver start() {
        try {
            return new TestReceiver();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public String url(String path) {
        return "http://localhost:" + server.getAddress().getPort() + path;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public TestReceiver reset() {
        received.clear();
        status = 200;
        delayMs = 0;
        location = null;
        behaviour = Behaviour.NORMAL;
        failuresLeft.set(0);
        return this;
    }

    public TestReceiver status(int status) {
        this.status = status;
        return this;
    }

    public TestReceiver delayMs(long delayMs) {
        this.delayMs = delayMs;
        return this;
    }

    public TestReceiver redirectTo(String location) {
        this.status = 302;
        this.location = location;
        return this;
    }

    public TestReceiver behaviour(Behaviour behaviour) {
        this.behaviour = behaviour;
        return this;
    }

    /** The next {@code count} requests fail with {@code failStatus}, then normal replies resume. */
    public TestReceiver failNext(int count, int failStatus) {
        this.failureStatus = failStatus;
        this.failuresLeft.set(count);
        return this;
    }

    public List<Received> received() {
        return List.copyOf(received);
    }

    public long countFor(String webhookId) {
        return received.stream().filter(r -> webhookId.equals(r.header("webhook-id"))).count();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.getFirst()));
            received.add(new Received(exchange.getRequestURI().getPath(), headers, body));
            sleep(delayMs);

            int reply = failuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? failureStatus : status;
            if (location != null) {
                exchange.getResponseHeaders().add("Location", location);
            }
            switch (behaviour) {
                case SLOW_DRIP -> {
                    exchange.sendResponseHeaders(reply, 0);
                    OutputStream out = exchange.getResponseBody();
                    for (int i = 0; i < 100; i++) {
                        out.write('x');
                        out.flush();
                        sleep(300);
                    }
                }
                case HUGE_REPLY -> {
                    byte[] big = new byte[100_000];
                    exchange.sendResponseHeaders(reply, big.length);
                    exchange.getResponseBody().write(big);
                }
                default -> {
                    byte[] small = "ok".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(reply, reply == 204 ? -1 : small.length);
                    if (reply != 204) {
                        exchange.getResponseBody().write(small);
                    }
                }
            }
        } catch (IOException e) {
            // The client gave up (for example after its deadline); nothing to do.
        }
    }

    private static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
