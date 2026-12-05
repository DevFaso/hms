package com.example.hms.upload;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A minimal clamd client over TCP: the {@code zINSTREAM} scan, plus
 * {@code zPING} and {@code zVERSION} for the health check. No library: the
 * protocol is a null-terminated command, then the bytes in chunks each led by
 * its length (4 bytes, big-endian), then a zero-length chunk; clamd answers
 * one null-terminated line.
 *
 * <p>clamd refuses a stream longer than its {@code StreamMaxLength} (25 MB by
 * default) and closes the connection. This client never sends more than
 * {@link #streamMaxBytes()}: a longer file is answered
 * {@link ScanLimitExceededException} without opening a connection, and a
 * stream that turns out longer than it said is cut there with the same answer.
 *
 * <p>Every exchange has one deadline, its timeout: the address lookup, the
 * connection, every write and every read. Past it the socket is closed and the
 * call ends with a {@link SocketTimeoutException}.
 */
public class ClamAvClient {

    /** The answer clamd gives when the stream went past its StreamMaxLength. */
    private static final String SIZE_LIMIT_REPLY = "size limit exceeded";
    private static final int CHUNK_BYTES = 64 * 1024;
    /** A reply line is short ("stream: OK", "stream: <name> FOUND"); anything longer is not a clamd reply. */
    private static final int MAX_REPLY_BYTES = 4 * 1024;
    /** Ends the scans that pass their deadline (one daemon thread for all of them). */
    private static final ScheduledExecutorService WATCHDOG =
        Executors.newSingleThreadScheduledExecutor(daemon("clamd-deadline"));
    /** Looks up the clamd host so the lookup can be bounded too (the JVM caches the answer). */
    private static final ExecutorService RESOLVER = Executors.newCachedThreadPool(daemon("clamd-resolve"));

    private final String host;
    private final int port;
    private final int timeoutMs;
    private final long streamMaxBytes;

    public ClamAvClient(String host, int port, int timeoutMs, long streamMaxBytes) {
        org.springframework.util.Assert.hasText(host, "clamd host is required");
        org.springframework.util.Assert.isTrue(port > 0 && port <= 65_535, "clamd port out of range");
        org.springframework.util.Assert.isTrue(timeoutMs > 0, "clamd timeout must be positive");
        org.springframework.util.Assert.isTrue(streamMaxBytes > 0, "clamd stream limit must be positive");
        this.host = host.trim();
        this.port = port;
        this.timeoutMs = timeoutMs;
        this.streamMaxBytes = streamMaxBytes;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public long streamMaxBytes() {
        return streamMaxBytes;
    }

    /** clamd's answer to one stream. */
    public record Reply(String line) {

        public boolean clean() {
            return line.endsWith(" OK") && !line.contains("FOUND");
        }

        public boolean infected() {
            return line.endsWith(" FOUND");
        }

        /** The signature clamd named, for the server log; never shown to the sender. */
        public String signature() {
            if (!infected()) {
                return null;
            }
            int colon = line.indexOf(':');
            String rest = colon >= 0 ? line.substring(colon + 1) : line;
            return rest.substring(0, rest.length() - " FOUND".length()).trim();
        }
    }

    /** The file is longer than clamd accepts in one stream: no verdict can be had for it. */
    public static class ScanLimitExceededException extends IOException {
        public ScanLimitExceededException(String message) {
            super(message);
        }
    }

    /**
     * Stream {@code content} to clamd and return its answer.
     *
     * @param declaredSize the size the caller knows, or a negative number when unknown
     * @throws ScanLimitExceededException when the content is longer than {@link #streamMaxBytes()}
     * @throws IOException when clamd cannot be reached, does not answer in time, or answers an error
     */
    public Reply scan(InputStream content, long declaredSize) throws IOException {
        if (declaredSize > streamMaxBytes) {
            throw new ScanLimitExceededException("the file is longer than the scanner's stream limit");
        }
        long started = System.nanoTime();
        InetSocketAddress address = resolve(started, timeoutMs);
        // One deadline for the whole exchange: SO_TIMEOUT bounds reads only, and a clamd that
        // stops reading would otherwise hold a blocked write (and its request thread) forever.
        // This method owns the socket and always closes it; the watchdog only closes it early.
        try (Socket socket = new Socket();
             Watchdog watchdog = new Watchdog(socket, remainingMs(started, timeoutMs))) {
            try {
                socket.connect(address, remainingMs(started, timeoutMs));
                socket.setSoTimeout(remainingMs(started, timeoutMs));
                return exchange(socket, content);
            } catch (ScanLimitExceededException tooLong) {
                throw tooLong;
            } catch (IOException failed) {
                throw watchdog.fired()
                    ? new SocketTimeoutException("the scanner did not finish within its deadline")
                    : failed;
            }
        }
    }

    private Reply exchange(Socket socket, InputStream content) throws IOException {
        OutputStream out = socket.getOutputStream();
        out.write(command("INSTREAM"));
        long sent = 0;
        byte[] buffer = new byte[CHUNK_BYTES];
        int read;
        try {
            while ((read = content.read(buffer)) > 0) {
                sent += read;
                if (sent > streamMaxBytes) {
                    throw new ScanLimitExceededException("the file is longer than the scanner's stream limit");
                }
                out.write(ByteBuffer.allocate(4).putInt(read).array());
                out.write(buffer, 0, read);
            }
            out.write(new byte[4]);
            out.flush();
        } catch (ScanLimitExceededException tooLong) {
            throw tooLong;
        } catch (IOException writeFailed) {
            // clamd closes the connection once its own limit is passed; its reply says so.
            String reply = readReplyQuietly(socket);
            if (reply != null && reply.toLowerCase(Locale.ROOT).contains(SIZE_LIMIT_REPLY)) {
                throw new ScanLimitExceededException("the scanner refused the stream as too long");
            }
            throw writeFailed;
        }
        String reply = readReply(socket.getInputStream());
        if (reply.toLowerCase(Locale.ROOT).contains(SIZE_LIMIT_REPLY)) {
            throw new ScanLimitExceededException("the scanner refused the stream as too long");
        }
        Reply answer = new Reply(reply);
        if (!answer.clean() && !answer.infected()) {
            throw new IOException("the scanner answered an error: " + reply);
        }
        return answer;
    }

    /** {@code true} when clamd answers {@code PONG}. */
    public boolean ping() throws IOException {
        return "PONG".equals(simpleCommand("PING", timeoutMs));
    }

    /** clamd's version line: engine version, signature database version and its date. */
    public String version() throws IOException {
        return simpleCommand("VERSION", timeoutMs);
    }

    /** The version line within a budget of its own, shorter than a scan's (the health probe). */
    public String version(int budgetMs) throws IOException {
        return simpleCommand("VERSION", Math.min(budgetMs, timeoutMs));
    }

    private String simpleCommand(String name, int budgetMs) throws IOException {
        long started = System.nanoTime();
        InetSocketAddress address = resolve(started, budgetMs);
        try (Socket socket = new Socket();
             Watchdog watchdog = new Watchdog(socket, remainingMs(started, budgetMs))) {
            try {
                socket.connect(address, remainingMs(started, budgetMs));
                socket.setSoTimeout(remainingMs(started, budgetMs));
                OutputStream out = socket.getOutputStream();
                out.write(command(name));
                out.flush();
                return readReply(socket.getInputStream());
            } catch (IOException failed) {
                throw watchdog.fired()
                    ? new SocketTimeoutException("the scanner did not answer within its deadline")
                    : failed;
            }
        }
    }

    /** The host's address, looked up within what is left of the budget (a lookup cannot be interrupted). */
    private InetSocketAddress resolve(long started, int budgetMs) throws IOException {
        Future<InetAddress> lookup = RESOLVER.submit(() -> InetAddress.getByName(host));
        try {
            return new InetSocketAddress(lookup.get(remainingMs(started, budgetMs), TimeUnit.MILLISECONDS), port);
        } catch (TimeoutException slow) {
            lookup.cancel(true);
            throw new SocketTimeoutException("the scanner's address did not resolve in time");
        } catch (ExecutionException failed) {
            UnknownHostException unknown = new UnknownHostException(host);
            unknown.initCause(failed.getCause());
            throw unknown;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted while resolving the scanner's address");
        }
    }

    /** Milliseconds left of the budget; a spent budget is a timeout. */
    private static int remainingMs(long started, int budgetMs) throws SocketTimeoutException {
        long left = budgetMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (left <= 0) {
            throw new SocketTimeoutException("the scanner did not answer within its deadline");
        }
        return (int) left;
    }

    /** Closes the socket when the deadline passes, which ends a blocked write or read with an error. */
    private static final class Watchdog implements AutoCloseable {
        private final ScheduledFuture<?> timer;
        private volatile boolean fired;

        /**
         * The caller owns {@code socket} and closes it; past the deadline this closes it early,
         * only if it is still open, to end a blocked write or read.
         */
        Watchdog(Socket socket, long delayMs) {
            this.timer = WATCHDOG.schedule(() -> expire(socket), delayMs, TimeUnit.MILLISECONDS);
        }

        private void expire(Socket socket) {
            if (socket.isClosed()) {
                return;
            }
            fired = true;
            try {
                socket.close();
            } catch (IOException ignored) {
                // closing is all the deadline does
            }
        }

        boolean fired() {
            return fired;
        }

        @Override
        public void close() {
            timer.cancel(false);
        }
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /** The {@code z} form: the command and the reply end with a null byte. */
    private static byte[] command(String name) {
        return ("z" + name + "\0").getBytes(StandardCharsets.US_ASCII);
    }

    private static String readReply(InputStream in) throws IOException {
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        int next;
        try {
            while ((next = in.read()) > 0) {
                if (reply.size() >= MAX_REPLY_BYTES) {
                    throw new IOException("the scanner's reply is too long");
                }
                reply.write(next);
            }
        } catch (SocketTimeoutException timedOut) {
            throw new SocketTimeoutException("the scanner did not answer in time");
        }
        if (reply.size() == 0) {
            throw new IOException("the scanner closed the connection without answering");
        }
        return reply.toString(StandardCharsets.US_ASCII).trim();
    }

    private static String readReplyQuietly(Socket socket) {
        try {
            return readReply(socket.getInputStream());
        } catch (IOException unreadable) {
            return null;
        }
    }
}
