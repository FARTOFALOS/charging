package com.chargewatch;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.zip.CRC32;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Minimal Tuya local-LAN client (protocol 3.3 / 3.4 / 3.5). Reads status for all versions;
 * writing data points (sendControl) is implemented for protocol 3.3 only.
 * Pure Java so the same class runs on Android and on a desktop JVM for testing.
 */
public class TuyaClient implements Closeable {
    public static final int PORT = 6668;

    static final int PREFIX_55AA = 0x000055AA, SUFFIX_55AA = 0x0000AA55;
    static final int PREFIX_6699 = 0x00006699, SUFFIX_6699 = 0x00009966;
    static final int SESS_START = 3, SESS_RESP = 4, SESS_FINISH = 5;
    static final int CONTROL = 7, STATUS = 8, HEART_BEAT = 9, DP_QUERY = 0x0a, DP_QUERY_NEW = 0x10, UPDATEDPS = 0x12;

    public static class Frame {
        public int cmd;
        public int seq;
        public Integer retcode;
        public String text; // decrypted payload (JSON) or null
    }

    private final String host;
    private final String devId;
    private final byte[] localKey;
    public final String version; // "3.3", "3.4" or "3.5"

    private Socket sock;
    private DataInputStream in;
    private OutputStream out;
    private int seq = 1;
    private byte[] sessionKey;
    private final SecureRandom rnd = new SecureRandom();

    public TuyaClient(String host, String devId, String localKey, String version) {
        this.host = host;
        this.devId = devId;
        this.localKey = localKey.getBytes(StandardCharsets.UTF_8);
        this.version = version;
        if (this.localKey.length != 16) throw new IllegalArgumentException("local_key must be 16 characters");
        if (!"3.3".equals(version) && !"3.4".equals(version) && !"3.5".equals(version))
            throw new IllegalArgumentException("unsupported Tuya protocol");
    }

    public void connect(int timeoutMs) throws IOException {
        sock = new Socket();
        sock.setTcpNoDelay(true);
        sock.connect(new InetSocketAddress(host, PORT), timeoutMs);
        sock.setSoTimeout(timeoutMs);
        in = new DataInputStream(sock.getInputStream());
        out = sock.getOutputStream();
        if (!"3.3".equals(version)) negotiateSessionKey();
    }

    public void setReadTimeout(int ms) throws IOException { sock.setSoTimeout(ms); }

    @Override
    public void close() {
        try { if (sock != null) sock.close(); } catch (IOException ignored) { }
    }

    /** Sends a status query. Reply (and later pushes) arrive via readFrame(). */
    public void sendQuery() throws IOException {
        long t = System.currentTimeMillis() / 1000;
        if ("3.3".equals(version)) {
            String json = "{\"gwId\":\"" + devId + "\",\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + t + "\"}";
            send(DP_QUERY, json.getBytes(StandardCharsets.UTF_8));
        } else {
            send(DP_QUERY_NEW, "{}".getBytes(StandardCharsets.UTF_8));
        }
    }

    /** True when this client can write data points (verified only for protocol 3.3). */
    public boolean canControl() { return "3.3".equals(version); }

    /**
     * Writes data points, e.g. {"115":18}. Only protocol 3.3 is implemented; the caller is responsible
     * for validating the values (ranges, caps) before sending anything to the charger.
     */
    public int sendControl(String dpsJson) throws IOException {
        if (!canControl()) throw new IOException("control is implemented for protocol 3.3 only");
        long t = System.currentTimeMillis() / 1000;
        String json = "{\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + t + "\",\"dps\":" + dpsJson + "}";
        int sequence = seq;
        send(CONTROL, json.getBytes(StandardCharsets.UTF_8));
        return sequence;
    }

    /** Asks the device to report the given data points (some firmware ignores this). Reply arrives as status frames. */
    public void sendUpdateDps(int[] ids) throws IOException {
        StringBuilder sb = new StringBuilder("{\"dpId\":[");
        for (int i = 0; i < ids.length; i++) sb.append(i == 0 ? "" : ",").append(ids[i]);
        sb.append("]}");
        send(UPDATEDPS, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void sendHeartbeat() throws IOException {
        String json = "{\"gwId\":\"" + devId + "\",\"devId\":\"" + devId + "\"}";
        send(HEART_BEAT, json.getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- session key (3.4 / 3.5)

    private void negotiateSessionKey() throws IOException {
        byte[] localNonce = new byte[16];
        rnd.nextBytes(localNonce);
        sendRaw(SESS_START, localNonce, localKey);
        RawFrame f;
        do { f = readFrameRaw(localKey); } while (f.cmd != SESS_RESP);
        byte[] p = f.raw;
        if (p == null || p.length < 48) throw new IOException("session negotiation failed (bad key or version?)");
        if (p.length > 48) p = Arrays.copyOfRange(p, p.length - 48, p.length);
        byte[] remoteNonce = Arrays.copyOfRange(p, 0, 16);
        byte[] check = Arrays.copyOfRange(p, 16, 48);
        if (!MessageDigest.isEqual(check, hmac(localKey, localNonce)))
            throw new IOException("session HMAC mismatch: wrong local_key");
        sendRaw(SESS_FINISH, hmac(localKey, remoteNonce), localKey);
        byte[] x = new byte[16];
        for (int i = 0; i < 16; i++) x[i] = (byte) (localNonce[i] ^ remoteNonce[i]);
        if ("3.4".equals(version)) {
            sessionKey = ecb(Cipher.ENCRYPT_MODE, localKey, x, false);
        } else {
            byte[] enc = gcm(Cipher.ENCRYPT_MODE, localKey, Arrays.copyOfRange(localNonce, 0, 12), null, x);
            sessionKey = Arrays.copyOfRange(enc, 0, 16);
        }
    }

    // ---------------------------------------------------------------- sending

    private void send(int cmd, byte[] json) throws IOException {
        sendRaw(cmd, json, "3.3".equals(version) ? localKey : sessionKey);
    }

    private void sendRaw(int cmd, byte[] plain, byte[] key) throws IOException {
        byte[] frame;
        int s = seq++;
        if ("3.5".equals(version)) {
            byte[] iv = new byte[12];
            rnd.nextBytes(iv);
            int len = 12 + plain.length + 16;
            ByteBuffer h = ByteBuffer.allocate(18);
            h.putInt(PREFIX_6699).putShort((short) 0).putInt(s).putInt(cmd).putInt(len);
            byte[] header = h.array();
            byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, iv, Arrays.copyOfRange(header, 4, 18), plain);
            ByteBuffer b = ByteBuffer.allocate(18 + 12 + ct.length + 4);
            b.put(header).put(iv).put(ct).putInt(SUFFIX_6699);
            frame = b.array();
        } else {
            byte[] payload = ecb(Cipher.ENCRYPT_MODE, key, plain, true);
            if (cmd == CONTROL && "3.3".equals(version)) {
                // Protocol 3.3 control frames carry a plain "3.3" + 12 zero bytes header in front of the encrypted payload.
                byte[] hdr = new byte[15];
                hdr[0] = '3'; hdr[1] = '.'; hdr[2] = '3';
                payload = concat(hdr, payload);
            }
            boolean v34 = "3.4".equals(version);
            int tail = v34 ? 32 : 4;
            ByteBuffer h = ByteBuffer.allocate(16 + payload.length);
            h.putInt(PREFIX_55AA).putInt(s).putInt(cmd).putInt(payload.length + tail + 4).put(payload);
            byte[] body = h.array();
            byte[] check;
            if (v34) {
                check = hmac(key, body);
            } else {
                CRC32 crc = new CRC32();
                crc.update(body);
                check = ByteBuffer.allocate(4).putInt((int) crc.getValue()).array();
            }
            ByteBuffer b = ByteBuffer.allocate(body.length + tail + 4);
            b.put(body).put(check).putInt(SUFFIX_55AA);
            frame = b.array();
        }
        out.write(frame);
        out.flush();
    }

    // ---------------------------------------------------------------- receiving

    private static class RawFrame extends Frame { byte[] raw; }

    /** Blocks until one frame arrives (or SocketTimeoutException). */
    public Frame readFrame() throws IOException {
        RawFrame f = readFrameRaw("3.3".equals(version) ? localKey : sessionKey);
        // A device error/negative ACK must never be passed to callers as usable telemetry.
        if (f.retcode != null && f.retcode.intValue() != 0) return f;
        if (f.raw != null && f.raw.length > 0) {
            byte[] p = f.raw;
            String v = version;
            if (p.length >= 15 && p[0] == v.charAt(0) && p[1] == '.' && p[2] == v.charAt(2))
                p = Arrays.copyOfRange(p, 15, p.length);
            f.text = new String(p, StandardCharsets.UTF_8).trim();
        }
        return f;
    }

    private RawFrame readFrameRaw(byte[] key) throws IOException {
        // Only a timeout before the first byte is an ordinary idle poll. Once a frame has
        // started, readFully can consume bytes before timing out. Continuing on that socket
        // would interpret its remainder as a new frame, so fail closed and reconnect instead.
        int first;
        try { first = in.readUnsignedByte(); }
        catch (SocketTimeoutException idle) { throw idle; }
        catch (IOException failed) { close(); throw failed; }
        try {
            int prefix = (first << 24) | (in.readUnsignedByte() << 16)
                    | (in.readUnsignedByte() << 8) | in.readUnsignedByte();
            return readFrameBody(key, prefix);
        } catch (IOException failed) {
            close();
            if (failed instanceof SocketTimeoutException)
                throw new IOException("incomplete Tuya frame: connection closed", failed);
            throw failed;
        }
    }

    private RawFrame readFrameBody(byte[] key, int prefix) throws IOException {
        int expectedPrefix = "3.5".equals(version) ? PREFIX_6699 : PREFIX_55AA;
        if (prefix != expectedPrefix) throw new IOException("invalid Tuya frame prefix");
        if (key == null || key.length != 16) throw new IOException("missing Tuya session key");
        RawFrame f = new RawFrame();
        if (prefix == PREFIX_6699) {
            byte[] hdr = new byte[14];
            in.readFully(hdr);
            ByteBuffer hb = ByteBuffer.wrap(hdr);
            hb.getShort();
            f.seq = hb.getInt();
            f.cmd = hb.getInt();
            int len = hb.getInt();
            if (len < 28 || len > 65536) throw new IOException("bad frame length " + len);
            byte[] body = new byte[len];
            in.readFully(body);
            if (in.readInt() != SUFFIX_6699) throw new IOException("invalid Tuya frame suffix");
            byte[] iv = Arrays.copyOfRange(body, 0, 12);
            byte[] ct = Arrays.copyOfRange(body, 12, len);
            byte[] p = gcm(Cipher.DECRYPT_MODE, key, iv, hdr, ct);
            if (p.length >= 4 && ((ByteBuffer.wrap(p).getInt() & 0xFFFFFF00) == 0
                    || (p.length > 4 && p[0] != '{' && p[4] == '{'))) {
                f.retcode = ByteBuffer.wrap(p).getInt();
                p = Arrays.copyOfRange(p, 4, p.length);
            }
            f.raw = p;
            return f;
        }
        f.seq = in.readInt();
        f.cmd = in.readInt();
        int len = in.readInt();
        boolean v34 = "3.4".equals(version);
        int tail = v34 ? 36 : 8;
        if (len < tail || len > 65536) throw new IOException("bad frame length " + len);
        byte[] rest = new byte[len];
        in.readFully(rest);
        if (ByteBuffer.wrap(rest, len - 4, 4).getInt() != SUFFIX_55AA)
            throw new IOException("invalid Tuya frame suffix");
        ByteBuffer signed = ByteBuffer.allocate(16 + len - tail);
        signed.putInt(prefix).putInt(f.seq).putInt(f.cmd).putInt(len).put(rest, 0, len - tail);
        byte[] receivedCheck = Arrays.copyOfRange(rest, len - tail, len - 4);
        byte[] expectedCheck;
        if (v34) {
            expectedCheck = hmac(key, signed.array());
        } else {
            CRC32 crc = new CRC32();
            crc.update(signed.array());
            expectedCheck = ByteBuffer.allocate(4).putInt((int) crc.getValue()).array();
        }
        if (!MessageDigest.isEqual(expectedCheck, receivedCheck))
            throw new IOException(v34 ? "Tuya frame HMAC mismatch" : "Tuya frame CRC mismatch");
        byte[] p = Arrays.copyOfRange(rest, 0, len - tail);
        if (p.length >= 4 && (ByteBuffer.wrap(p).getInt() & 0xFFFFFF00) == 0) {
            f.retcode = ByteBuffer.wrap(p).getInt();
            p = Arrays.copyOfRange(p, 4, p.length);
        }
        if (f.retcode != null && f.retcode.intValue() != 0) return f;
        if (p.length == 0) { f.raw = p; return f; }
        if ("3.3".equals(version) && p.length >= 15 && p[0] == '3' && p[1] == '.' && p[2] == '3')
            p = Arrays.copyOfRange(p, 15, p.length);
        if (p.length % 16 != 0) throw new IOException("invalid encrypted Tuya payload length");
        f.raw = ecb(Cipher.DECRYPT_MODE, key, p, true);
        return f;
    }

    // ---------------------------------------------------------------- crypto helpers

    static byte[] ecb(int mode, byte[] key, byte[] data, boolean pad) throws IOException {
        try {
            Cipher c = Cipher.getInstance(pad ? "AES/ECB/PKCS5Padding" : "AES/ECB/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"));
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IOException("AES-ECB failed (wrong local_key?): " + e.getMessage());
        }
    }

    static byte[] gcm(int mode, byte[] key, byte[] iv, byte[] aad, byte[] data) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            if (aad != null) c.updateAAD(aad);
            return c.doFinal(data);
        } catch (Exception e) {
            throw new IOException("AES-GCM failed (wrong local_key?): " + e.getMessage());
        }
    }

    static byte[] hmac(byte[] key, byte[] data) throws IOException {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(data);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /** Tries 3.3, 3.4, 3.5 and returns the version that answers a status query, or null. */
    public static String detectVersion(String host, String devId, String key, int timeoutMs) {
        for (String v : new String[]{"3.3", "3.4", "3.5"}) {
            TuyaClient c = new TuyaClient(host, devId, key, v);
            try {
                c.connect(timeoutMs);
                c.sendQuery();
                long end = System.currentTimeMillis() + timeoutMs;
                while (System.currentTimeMillis() < end) {
                    Frame f = c.readFrame();
                    if (f.text != null && f.text.contains("\"dps\"")) return v;
                }
            } catch (SocketTimeoutException e) {
                // try next version
            } catch (IOException e) {
                // try next version
            } finally {
                c.close();
            }
        }
        return null;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    @SuppressWarnings("unused")
    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }
}
