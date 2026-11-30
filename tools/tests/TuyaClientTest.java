package com.chargewatch;

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Offline regression tests; only loopback sockets, synthetic key and synthetic telemetry. */
public final class TuyaClientTest {
    private static final byte[] KEY = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] JSON = "{\"dps\":{\"101\":\"charing\",\"105\":188}}".getBytes(StandardCharsets.UTF_8);
    private static int passed;

    private static final class Link implements AutoCloseable {
        final Socket sender, receiver;
        final TuyaClient client;
        Link(String version) throws Exception {
            try (ServerSocket listener = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
                sender = new Socket(java.net.InetAddress.getLoopbackAddress(), listener.getLocalPort());
                receiver = listener.accept();
            }
            receiver.setSoTimeout(150);
            client = new TuyaClient("127.0.0.1", "synthetic-device", new String(KEY, StandardCharsets.US_ASCII), version);
            // Bind an already established test transport without negotiating against a real station.
            set("sock", receiver);
            set("in", new DataInputStream(receiver.getInputStream()));
            set("out", receiver.getOutputStream());
            set("sessionKey", KEY.clone());
        }
        void set(String name, Object value) throws Exception {
            Field f = TuyaClient.class.getDeclaredField(name); f.setAccessible(true); f.set(client, value);
        }
        void write(byte[] bytes) throws Exception { sender.getOutputStream().write(bytes); sender.getOutputStream().flush(); }
        public void close() throws IOException { client.close(); sender.close(); receiver.close(); }
    }

    // Build incoming frames independently, using JCE directly rather than TuyaClient helpers.
    private static byte[] legacy(String version, byte[] plain, int rc, boolean versionHeader) throws Exception {
        Cipher aes = Cipher.getInstance("AES/ECB/PKCS5Padding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"));
        byte[] encrypted = plain == null ? new byte[0] : aes.doFinal(plain);
        byte[] v = versionHeader ? new byte[15] : new byte[0];
        if (versionHeader) System.arraycopy("3.3".getBytes(StandardCharsets.US_ASCII), 0, v, 0, 3);
        int checkSize = "3.4".equals(version) ? 32 : 4;
        byte[] body = ByteBuffer.allocate(16 + 4 + v.length + encrypted.length)
                .putInt(0x55aa).putInt(71).putInt(8)
                .putInt(4 + v.length + encrypted.length + checkSize + 4)
                .putInt(rc).put(v).put(encrypted).array();
        byte[] check;
        if (checkSize == 32) {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(KEY, "HmacSHA256")); check = mac.doFinal(body);
        } else {
            CRC32 crc = new CRC32(); crc.update(body); check = ByteBuffer.allocate(4).putInt((int) crc.getValue()).array();
        }
        return ByteBuffer.allocate(body.length + check.length + 4).put(body).put(check).putInt(0xaa55).array();
    }

    private static byte[] modern(int rc) throws Exception {
        byte[] nonce = new byte[12]; Arrays.fill(nonce, (byte) 9);
        byte[] plain = ByteBuffer.allocate(4 + JSON.length).putInt(rc).put(JSON).array();
        byte[] header = ByteBuffer.allocate(18).putInt(0x6699).putShort((short) 0).putInt(72).putInt(8)
                .putInt(12 + plain.length + 16).array();
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, nonce));
        aes.updateAAD(Arrays.copyOfRange(header, 4, 18));
        byte[] encrypted = aes.doFinal(plain);
        return ByteBuffer.allocate(header.length + nonce.length + encrypted.length + 4)
                .put(header).put(nonce).put(encrypted).putInt(0x9966).array();
    }

    private static void success(String name) { passed++; System.out.println("PASS " + name); }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    private static void valid(String version, byte[] frame, String name) throws Exception {
        try (Link link = new Link(version)) {
            link.write(frame);
            TuyaClient.Frame got = link.client.readFrame();
            require(new String(JSON, StandardCharsets.UTF_8).equals(got.text), "telemetry mismatch");
            require(!link.receiver.isClosed(), "valid frame closed connection");
        }
        success(name);
    }

    private static void invalid(String version, byte[] frame, String name) throws Exception {
        try (Link link = new Link(version)) {
            link.write(frame);
            try { link.client.readFrame(); throw new AssertionError("corrupt frame accepted: " + name); }
            catch (IOException expected) {
                require(!(expected instanceof SocketTimeoutException), "partial/corrupt frame treated as idle");
                require(link.receiver.isClosed(), "bad frame did not close connection");
            }
        }
        success(name);
    }

    public static void main(String[] args) throws Exception {
        valid("3.3", legacy("3.3", JSON, 0, true), "3.3 encrypted status with version prefix");
        valid("3.3", legacy("3.3", JSON, 0, false), "3.3 encrypted status without version prefix");
        valid("3.4", legacy("3.4", JSON, 0, false), "3.4 HMAC authenticated status");
        valid("3.5", modern(0), "3.5 GCM authenticated status");
        for (int code : new int[]{1024, -1}) {
            try (Link link = new Link("3.5")) {
                link.write(modern(code));
                TuyaClient.Frame result = link.client.readFrame();
                require(result.text == null && result.retcode == code, "wide error code exposed telemetry");
            }
            success("3.5 non-byte error code " + code + " is not telemetry");
        }
        for (String version : new String[]{"3.3", "3.4", "3.5"}) {
            byte[] bytes = "3.5".equals(version) ? modern(0) : legacy(version, JSON, 0, false);
            byte[] bad = bytes.clone(); bad[bad.length - 5] ^= 1;
            invalid(version, bad, version + " checksum/tag corruption");
            bad = bytes.clone(); bad[bad.length - 1] ^= 1;
            invalid(version, bad, version + " footer corruption");
            bad = bytes.clone(); bad[0] = 1;
            invalid(version, bad, version + " prefix corruption");
            bad = bytes.clone();
            ByteBuffer.wrap(bad).putInt("3.5".equals(version) ? 14 : 12, 70000);
            invalid(version, bad, version + " oversized length");
            bad = bytes.clone();
            ByteBuffer.wrap(bad).putInt("3.5".equals(version) ? 14 : 12, 1);
            invalid(version, bad, version + " undersized length");
            try (Link link = new Link(version)) {
                link.write("3.5".equals(version) ? modern(1) : legacy(version, JSON, 1, false));
                require(link.client.readFrame().text == null, "error response exposed telemetry");
            }
            success(version + " error response is not telemetry");
        }
        byte[] complete = legacy("3.3", JSON, 0, false);
        invalid("3.3", Arrays.copyOf(complete, 2), "timeout halfway through prefix reconnects");
        invalid("3.3", Arrays.copyOf(complete, 18), "timeout halfway through payload reconnects");
        try (Link link = new Link("3.3")) {
            try { link.client.readFrame(); throw new AssertionError("expected idle timeout"); }
            catch (SocketTimeoutException expected) { require(!link.receiver.isClosed(), "idle timeout closed socket"); }
            link.write(complete);
            require(link.client.readFrame().text != null, "idle connection not reusable");
        }
        success("idle timeout preserves usable connection");
        try (Link link = new Link("3.3")) {
            link.write(Arrays.copyOf(complete, 20)); link.sender.shutdownOutput();
            try { link.client.readFrame(); throw new AssertionError("truncated EOF accepted"); }
            catch (IOException expected) { require(link.receiver.isClosed(), "truncated EOF not closed"); }
        }
        success("truncated EOF reconnects");
        try (Link link = new Link("3.3")) {
            link.write(ByteBuffer.allocate(complete.length * 2).put(complete).put(complete).array());
            require(link.client.readFrame().text != null && link.client.readFrame().text != null, "coalesced packets lost");
        }
        success("coalesced frames decoded separately");
        try (Link link = new Link("3.3")) {
            link.write(legacy("3.3", null, 0, false));
            TuyaClient.Frame ack = link.client.readFrame();
            require(ack.text == null && ack.retcode.intValue() == 0, "empty ACK should not be telemetry");
        }
        success("empty ACK is not telemetry");
        for (String version : new String[]{"3.4", "3.5"}) {
            try (Link link = new Link(version)) {
                try { link.client.sendControl("{\"115\":8}"); throw new AssertionError("unverified write allowed"); }
                catch (IOException expected) { }
                require(link.sender.getInputStream().available() == 0, "forbidden control wrote bytes");
            }
            success(version + " control remains prohibited");
        }
        System.out.println("Protocol tests passed: " + passed);
    }
}
