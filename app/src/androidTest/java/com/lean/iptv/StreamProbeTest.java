package com.lean.iptv;

import org.junit.*;
import static org.junit.Assert.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Device-local fixtures. No external streams or network changes required. */
public class StreamProbeTest {
    private ServerSocket server;
    private String base;
    private volatile boolean outage;

    @Before public void start() throws Exception {
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        base = "http://127.0.0.1:" + server.getLocalPort() + "/";
        new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(2000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                    String path = reader.readLine().split(" ")[1];
                    while (!reader.readLine().isEmpty()) {}
                    byte[] body;
                    String status = "200 OK";
                    if (path.equals("/master.m3u8")) {
                        body = bytes("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300000\nlive.m3u8\n");
                    } else if (path.equals("/busy.m3u8")) {
                        status = "503 Service Unavailable";
                        body = new byte[0];
                    } else if (path.endsWith(".m3u8")) {
                        body = bytes("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n"
                                + path.substring(1).replace(".m3u8", ".ts") + "\n");
                    } else if (path.equals("/live.ts") && !outage) {
                        body = new byte[188 * 6];
                        for (int i = 0; i < body.length; i += 188) body[i] = 0x47;
                    } else if (path.equals("/login.ts")) {
                        body = bytes("<html>Sign in</html>" + new String(new char[1200]));
                    } else {
                        status = "404 Not Found";
                        body = new byte[0];
                    }
                    OutputStream out = socket.getOutputStream();
                    out.write(bytes("HTTP/1.1 " + status + "\r\nContent-Length: " + body.length
                            + "\r\nConnection: close\r\n\r\n"));
                    out.write(body);
                } catch (IOException ignored) {}
            }
        }).start();
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    @After public void close() throws IOException { server.close(); }

    @Test public void outageAndRecovery() {
        assertTrue(StreamProbe.check(base + "master.m3u8"));
        outage = true;
        assertFalse(StreamProbe.check(base + "master.m3u8"));
        outage = false;
        assertTrue(StreamProbe.check(base + "master.m3u8"));
    }

    @Test public void rejectsBrokenAndLoginSegments() {
        assertFalse(StreamProbe.check(base + "missing.m3u8"));
        assertFalse(StreamProbe.check(base + "login.m3u8"));
        assertFalse(StreamProbe.check(base + "missing.ts"));
        assertTrue(StreamProbe.check(base + "live.ts"));
        assertEquals(StreamProbe.Result.DEFINITE_FAILURE, StreamProbe.probe(base + "missing.m3u8"));
        assertEquals(StreamProbe.Result.DEFINITE_FAILURE, StreamProbe.probe(base + "login.m3u8"));
        assertEquals(StreamProbe.Result.TRANSIENT_FAILURE, StreamProbe.probe(base + "busy.m3u8"));
        assertEquals(StreamProbe.Result.OK, StreamProbe.probe(base + "live.ts"));
    }

    @Test public void searchAcceptsBothNumeralSystems() {
        Channel c = new Channel("Channel 24", "url", "Bangla", null);
        assertTrue(c.search.contains(Guide.searchKey("চ্যানেল 24")));
        assertTrue(c.search.contains(Guide.searchKey("channel২৪")));
        assertTrue(c.search.contains(Guide.searchKey("চ্যানেল২৪")));
    }

    @Test public void localNamesAndCategories() {
        Channel c = new Channel("[BD] Somoy TV HD (720p)", "url", "General", null);
        assertEquals("সময় টিভি", c.title);
        assertTrue(c.matches(Guide.NEWS));
        assertTrue(c.matches(Guide.BANGLA));
        assertEquals("১০২", Guide.digits(102));
        assertEquals(Guide.title("Enter10 Bangla"), Guide.title("Enter 10 Bangla"));
    }
}
