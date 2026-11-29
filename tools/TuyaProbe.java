import com.chargewatch.TuyaClient;

/**
 * Desktop test: java -cp <classes> TuyaProbe <ip> <devId> <localKey> [seconds]
 * Detects the protocol version and prints every status frame for N seconds.
 * Read-only: sends only status queries.
 */
public class TuyaProbe {
    public static void main(String[] a) throws Exception {
        if (a.length < 3) {
            System.out.println("usage: TuyaProbe <ip> <devId> <localKey> [seconds]");
            return;
        }
        int secs = a.length > 3 ? Integer.parseInt(a[3]) : 30;
        String v = TuyaClient.detectVersion(a[0], a[1], a[2], 4000);
        System.out.println("protocol version: " + v);
        if (v == null) return;
        TuyaClient c = new TuyaClient(a[0], a[1], a[2], v);
        c.connect(4000);
        c.setReadTimeout(1000);
        long end = System.currentTimeMillis() + secs * 1000L;
        long nextQuery = 0;
        while (System.currentTimeMillis() < end) {
            if (System.currentTimeMillis() >= nextQuery) {
                c.sendQuery();
                nextQuery = System.currentTimeMillis() + 5000;
            }
            try {
                TuyaClient.Frame f = c.readFrame();
                System.out.println(String.format("%tT cmd=%d rc=%s %s", System.currentTimeMillis(), f.cmd, f.retcode, f.text));
            } catch (java.net.SocketTimeoutException ignored) {
            }
        }
        c.close();
    }
}
