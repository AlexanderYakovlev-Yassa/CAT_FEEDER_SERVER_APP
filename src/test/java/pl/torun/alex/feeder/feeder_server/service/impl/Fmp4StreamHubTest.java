package pl.torun.alex.feeder.feeder_server.service.impl;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Fmp4StreamHubTest {

    private static byte[] box(String type, byte[] payload) {
        byte[] out = new byte[8 + payload.length];
        ByteBuffer.wrap(out, 0, 4).putInt(out.length);
        System.arraycopy(type.getBytes(StandardCharsets.ISO_8859_1), 0, out, 4, 4);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] keyframeMoof() {
        byte[] tfhd = box("tfhd", new byte[]{0, 0, 0, 0, 0, 0, 0, 1}); // track_ID = 1
        // trun: flags=0x000004 (first_sample_flags_present), sample_count=1, first_sample_flags=0x02000000 (sync)
        byte[] trunPayload = new byte[12];
        ByteBuffer.wrap(trunPayload).putInt(0x00000004).putInt(1).putInt(0x02000000);
        byte[] trun = box("trun", trunPayload);

        byte[] trafContent = new byte[tfhd.length + trun.length];
        System.arraycopy(tfhd, 0, trafContent, 0, tfhd.length);
        System.arraycopy(trun, 0, trafContent, tfhd.length, trun.length);
        return box("moof", box("traf", trafContent));
    }

    @Test
    void fansOutSingleUpstreamConnectionToTwoClients() throws Exception {
        AtomicInteger upstreamConnections = new AtomicInteger(0);
        CountDownLatch bothConnected = new CountDownLatch(2);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/x/fmp4.cgi", exchange -> {
            upstreamConnections.incrementAndGet();
            exchange.getResponseHeaders().add("Content-Type", "video/mp4");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(box("ftyp", new byte[]{1, 2, 3, 4}));
                out.write(box("moov", new byte[]{5, 6, 7, 8}));
                out.flush();
                // Keep sending fragments until clients disconnect
                byte[] moof = keyframeMoof();
                byte[] mdat = box("mdat", new byte[]{9, 10, 11, 12});
                for (int i = 0; i < 40; i++) {
                    out.write(moof);
                    out.write(mdat);
                    out.flush();
                    Thread.sleep(50);
                }
            } catch (Exception ignored) {
            }
        });
        server.start();

        try {
            String host = "127.0.0.1:" + server.getAddress().getPort();
            Fmp4StreamHub hub = new Fmp4StreamHub();
            ExecutorService pool = Executors.newFixedThreadPool(2);

            ByteArrayOutputStream client1Out = new ByteArrayOutputStream();
            ByteArrayOutputStream client2Out = new ByteArrayOutputStream();

            OutputStream capped1 = new OutputStream() {
                @Override
                public void write(int b) {
                    client1Out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws java.io.IOException {
                    client1Out.write(b, off, len);
                    if (client1Out.size() >= 120) {
                        bothConnected.countDown();
                        throw new java.io.IOException("client1 done");
                    }
                }
            };

            OutputStream capped2 = new OutputStream() {
                @Override
                public void write(int b) {
                    client2Out.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) throws java.io.IOException {
                    client2Out.write(b, off, len);
                    if (client2Out.size() >= 120) {
                        bothConnected.countDown();
                        throw new java.io.IOException("client2 done");
                    }
                }
            };

            pool.submit(() -> {
                try {
                    hub.streamToClient("Cam", 0, host, "u", "p", capped1);
                } catch (Exception ignored) {
                }
            });
            Thread.sleep(80);
            pool.submit(() -> {
                try {
                    hub.streamToClient("Cam", 0, host, "u", "p", capped2);
                } catch (Exception ignored) {
                }
            });

            assertTrue(bothConnected.await(5, TimeUnit.SECONDS));
            pool.shutdownNow();

            assertEquals(1, upstreamConnections.get(), "Should open only 1 upstream connection for 2 clients");
            assertTrue(client1Out.size() >= 120);
            assertTrue(client2Out.size() >= 120);
        } finally {
            server.stop(0);
        }
    }
}
