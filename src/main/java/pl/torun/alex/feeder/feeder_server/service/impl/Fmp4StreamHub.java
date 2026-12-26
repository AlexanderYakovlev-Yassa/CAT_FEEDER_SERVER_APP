package pl.torun.alex.feeder.feeder_server.service.impl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 1-to-N broadcaster for Thingino fMP4 live streams (/x/fmp4.cgi?ch=N).
 * Maintains at most one upstream HTTP connection per (camera, channel) while
 * one or more clients are watching, and fans out MP4 fragments to all clients.
 */
public class Fmp4StreamHub {

    private static final Logger log = LoggerFactory.getLogger(Fmp4StreamHub.class);
    private static final int MAX_GOP_BYTES = 4 * 1024 * 1024;
    private static final int SUBSCRIBER_QUEUE_CAPACITY = 160;
    private static final byte[] POISON_PILL = new byte[0];

    private final ConcurrentHashMap<String, StreamSession> sessions = new ConcurrentHashMap<>();

    public void streamToClient(
            String cameraName,
            int channel,
            String host,
            String user,
            String password,
            OutputStream clientOut) throws IOException {

        String key = cameraName + ":ch" + channel;
        final Subscriber[] subHolder = new Subscriber[1];
        StreamSession session = sessions.compute(key, (k, existing) -> {
            StreamSession target = (existing == null || !existing.isAlive())
                    ? new StreamSession(key, host, channel, user, password)
                    : existing;
            subHolder[0] = target.subscribe();
            if (target != existing) {
                target.start();
            }
            return target;
        });

        Subscriber subscriber = subHolder[0];
        try {
            if (!session.awaitInit(10, TimeUnit.SECONDS)) {
                throw new IOException("Timed out waiting for camera fMP4 stream initialization: " + key);
            }

            byte[] init = session.getInitSegment();
            if (init == null || init.length == 0) {
                throw new IOException("Camera fMP4 stream failed to initialize: " + key);
            }

            clientOut.write(init);
            clientOut.flush();

            while (session.isAlive()) {
                byte[] fragment = subscriber.queue.poll(5, TimeUnit.SECONDS);
                if (fragment == null) {
                    continue;
                }
                if (fragment == POISON_PILL) {
                    break;
                }
                clientOut.write(fragment);
                clientOut.flush();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            sessions.computeIfPresent(key, (k, current) -> {
                if (current == session) {
                    session.unsubscribe(subscriber);
                    if (session.subscriberCount() == 0) {
                        session.stop();
                        return null;
                    }
                }
                return current;
            });
            // Ensure subscriber is unsubscribed even if session was already evicted from map
            session.unsubscribe(subscriber);
        }
    }

    private static final class Subscriber {
        volatile boolean waitingForKeyframe = true;
        final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(SUBSCRIBER_QUEUE_CAPACITY);
    }

    private static final class StreamSession {
        private final String key;
        private final String host;
        private final int channel;
        private final String user;
        private final String password;

        private final AtomicBoolean running = new AtomicBoolean(true);
        private final CountDownLatch initLatch = new CountDownLatch(1);
        private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();
        private final Object gopLock = new Object();

        private volatile byte[] initSegment;
        private final List<byte[]> currentGop = new ArrayList<>();
        private int currentGopBytes = 0;

        private volatile HttpURLConnection activeConnection;
        private Thread readerThread;

        StreamSession(String key, String host, int channel, String user, String password) {
            this.key = key;
            this.host = host;
            this.channel = channel;
            this.user = user;
            this.password = password;
        }

        void start() {
            readerThread = new Thread(this::runUpstreamLoop, "fmp4-hub-" + key);
            readerThread.setDaemon(true);
            readerThread.start();
        }

        boolean isAlive() {
            return running.get();
        }

        boolean awaitInit(long timeout, TimeUnit unit) throws InterruptedException {
            return initLatch.await(timeout, unit);
        }

        byte[] getInitSegment() {
            return initSegment;
        }

        Subscriber subscribe() {
            Subscriber sub = new Subscriber();
            subscribers.add(sub);
            log.info("Subscriber joined {} (total: {})", key, subscribers.size());
            return sub;
        }

        void unsubscribe(Subscriber sub) {
            if (subscribers.remove(sub)) {
                log.info("Subscriber left {} (remaining: {})", key, subscribers.size());
            }
        }

        int subscriberCount() {
            return subscribers.size();
        }

        void stop() {
            if (running.compareAndSet(true, false)) {
                log.info("Stopping upstream fMP4 session {}", key);
                HttpURLConnection conn = activeConnection;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                    }
                }
                for (Subscriber sub : subscribers) {
                    sub.queue.offer(POISON_PILL);
                }
                initLatch.countDown();
            }
        }

        private void runUpstreamLoop() {
            String urlStr = "http://" + host + "/x/fmp4.cgi?ch=" + channel;
            try {
                HttpURLConnection conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
                activeConnection = conn;
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(10000);
                if (user != null && password != null) {
                    String auth = Base64.getEncoder().encodeToString(
                            (user + ":" + password).getBytes(StandardCharsets.UTF_8));
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }

                int status = conn.getResponseCode();
                if (status != 200) {
                    throw new IOException("Camera returned HTTP " + status + " for " + urlStr);
                }

                try (InputStream in = conn.getInputStream()) {
                    readMp4Stream(in);
                }
            } catch (Exception e) {
                if (running.get()) {
                    log.warn("Upstream fMP4 session {} ended with error: {}", key, e.getMessage());
                }
            } finally {
                stop();
            }
        }

        private void readMp4Stream(InputStream in) throws IOException {
            ByteArrayOutputStream initBuf = new ByteArrayOutputStream(2048);
            byte[] pendingMoof = null;

            while (running.get()) {
                byte[] header = readExactOrNull(in, 8);
                if (header == null) {
                    break;
                }
                long rawSize = ByteBuffer.wrap(header, 0, 4).getInt() & 0xFFFFFFFFL;
                String type = new String(header, 4, 4, StandardCharsets.ISO_8859_1);
                if (rawSize < 8 || rawSize > 16 * 1024 * 1024) {
                    throw new IOException("Invalid MP4 box size " + rawSize + " for type " + type);
                }
                int payloadLen = (int) (rawSize - 8);
                byte[] box = new byte[(int) rawSize];
                System.arraycopy(header, 0, box, 0, 8);
                readExact(in, box, 8, payloadLen);

                if (initSegment == null) {
                    if ("ftyp".equals(type) || "moov".equals(type)) {
                        initBuf.write(box);
                        if ("moov".equals(type)) {
                            initSegment = initBuf.toByteArray();
                            initLatch.countDown();
                            log.info("Initialized fMP4 stream {} ({} bytes)", key, initSegment.length);
                        }
                        continue;
                    }
                }

                if ("moof".equals(type)) {
                    pendingMoof = box;
                } else if ("mdat".equals(type) && pendingMoof != null) {
                    byte[] fragment = new byte[pendingMoof.length + box.length];
                    System.arraycopy(pendingMoof, 0, fragment, 0, pendingMoof.length);
                    System.arraycopy(box, 0, fragment, pendingMoof.length, box.length);
                    boolean keyframe = isVideoKeyframe(pendingMoof);
                    pendingMoof = null;
                    broadcastFragment(fragment, keyframe);
                } else {
                    pendingMoof = null;
                }
            }
        }

        private void broadcastFragment(byte[] fragment, boolean keyframe) {
            for (Subscriber sub : subscribers) {
                if (sub.waitingForKeyframe) {
                    if (!keyframe) {
                        continue;
                    }
                    sub.waitingForKeyframe = false;
                }
                if (!sub.queue.offer(fragment)) {
                    // Drop oldest fragment for slow consumer so live latency stays low
                    sub.queue.poll();
                    sub.queue.offer(fragment);
                }
            }
        }

        /**
         * Inspects a moof box (traf -> tfhd / trun) to detect a video sync sample (keyframe).
         */
        private static boolean isVideoKeyframe(byte[] moof) {
            int trackId = -1;
            boolean syncSample = false;

            int pos = 8;
            while (pos + 8 <= moof.length) {
                int size = ByteBuffer.wrap(moof, pos, 4).getInt();
                String type = new String(moof, pos + 4, 4, StandardCharsets.ISO_8859_1);
                if (size < 8 || pos + size > moof.length) break;

                if ("traf".equals(type)) {
                    int tPos = pos + 8;
                    int tEnd = pos + size;
                    while (tPos + 8 <= tEnd) {
                        int cSize = ByteBuffer.wrap(moof, tPos, 4).getInt();
                        String cType = new String(moof, tPos + 4, 4, StandardCharsets.ISO_8859_1);
                        if (cSize < 8 || tPos + cSize > tEnd) break;

                        if ("tfhd".equals(cType) && cSize >= 16) {
                            trackId = ByteBuffer.wrap(moof, tPos + 12, 4).getInt();
                        } else if ("trun".equals(cType) && cSize >= 16) {
                            int flags = ByteBuffer.wrap(moof, tPos + 8, 4).getInt() & 0x00FFFFFF;
                            int offset = tPos + 16; // after fullbox header + sample_count
                            if ((flags & 0x000001) != 0) offset += 4; // data_offset
                            if ((flags & 0x000004) != 0 && offset + 4 <= tPos + cSize) {
                                int firstSampleFlags = ByteBuffer.wrap(moof, offset, 4).getInt();
                                syncSample = ((firstSampleFlags >> 24) & 0x3) == 2
                                        && (firstSampleFlags & 0x00010000) == 0;
                            } else if ((flags & 0x000400) != 0) {
                                if ((flags & 0x000100) != 0) offset += 4; // sample_duration
                                if ((flags & 0x000200) != 0) offset += 4; // sample_size
                                if (offset + 4 <= tPos + cSize) {
                                    int sampleFlags = ByteBuffer.wrap(moof, offset, 4).getInt();
                                    syncSample = ((sampleFlags >> 24) & 0x3) == 2
                                            && (sampleFlags & 0x00010000) == 0;
                                }
                            }
                        }
                        tPos += cSize;
                    }
                }
                pos += size;
            }
            return trackId == 1 && syncSample;
        }

        private static byte[] readExactOrNull(InputStream in, int len) throws IOException {
            byte[] buf = new byte[len];
            int total = 0;
            while (total < len) {
                int n = in.read(buf, total, len - total);
                if (n < 0) {
                    if (total == 0) return null;
                    throw new EOFException("Unexpected EOF reading MP4 box header");
                }
                total += n;
            }
            return buf;
        }

        private static void readExact(InputStream in, byte[] buf, int off, int len) throws IOException {
            int total = 0;
            while (total < len) {
                int n = in.read(buf, off + total, len - total);
                if (n < 0) {
                    throw new EOFException("Unexpected EOF reading MP4 box payload");
                }
                total += n;
            }
        }
    }
}
