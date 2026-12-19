package com.chargewatch;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Finds the charger when its IP changes (Android hotspots pick a new random subnet
 * every time they are switched on). Scans the local /24 networks for hosts that
 * accept TCP on the Tuya port and keeps the one that answers a status query
 * with the configured device id and local key.
 */
final class Discovery {
    private Discovery() { }

    static String find(String devId, String key, String version, boolean wifiOnly) {
        List<String> candidates = openHosts(wifiOnly);
        for (String host : candidates) {
            String v = ("auto".equals(version) || version.isEmpty()) ? null : version;
            if (v == null) v = TuyaClient.detectVersion(host, devId, key, 3000);
            else if (!answers(host, devId, key, v)) v = null;
            if (v != null) return host + "|" + v;
        }
        return null;
    }

    private static boolean answers(String host, String devId, String key, String version) {
        TuyaClient c = new TuyaClient(host, devId, key, version);
        try {
            c.connect(3000);
            c.sendQuery();
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                TuyaClient.Frame f = c.readFrame();
                if (f.text != null && f.text.contains("\"dps\"")) return true;
            }
        } catch (Exception ignored) {
        } finally {
            c.close();
        }
        return false;
    }

    /** Hosts with the Tuya port open on every private IPv4 /24 this phone is attached to. */
    private static List<String> openHosts(boolean wifiOnly) {
        final List<String> found = Collections.synchronizedList(new ArrayList<String>());
        ExecutorService pool = Executors.newFixedThreadPool(48);
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                if (wifiOnly && !ni.getName().matches("(swlan|wlan|ap).*")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    byte[] b = a.getAddress();
                    final String base = (b[0] & 255) + "." + (b[1] & 255) + "." + (b[2] & 255) + ".";
                    final int self = b[3] & 255;
                    for (int i = 1; i < 255; i++) {
                        if (i == self) continue;
                        final String host = base + i;
                        pool.execute(new Runnable() {
                            @Override public void run() {
                                Socket s = new Socket();
                                try {
                                    s.connect(new InetSocketAddress(host, TuyaClient.PORT), 500);
                                    found.add(host);
                                } catch (Exception ignored) {
                                } finally {
                                    try { s.close(); } catch (Exception ignored) { }
                                }
                            }
                        });
                    }
                }
            }
        } catch (Exception ignored) {
        }
        pool.shutdown();
        try { pool.awaitTermination(30, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return new ArrayList<String>(found);
    }
}
