package com.example.hms.upload;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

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
 */
public class ClamAvClient {

    /** The answer clamd gives when the stream went past its StreamMaxLength. */
    private static final String SIZE_LIMIT_REPLY = "size limit exceeded";
    private static final int CHUNK_BYTES = 64 * 1024;
    /** A reply line is short ("stream: OK", "stream: <name> FOUND"); anything longer is not a clamd reply. */
    private static final int MAX_REPLY_BYTES = 4 * 1024;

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
        try (Socket socket = connect()) {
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
    }

    /** {@code true} when clamd answers {@code PONG}. */
    public boolean ping() throws IOException {
        return "PONG".equals(simpleCommand("PING"));
    }

    /** clamd's version line: engine version, signature database version and its date. */
    public String version() throws IOException {
        return simpleCommand("VERSION");
    }

    private String simpleCommand(String name) throws IOException {
        try (Socket socket = connect()) {
            OutputStream out = socket.getOutputStream();
            out.write(command(name));
            out.flush();
            return readReply(socket.getInputStream());
        }
    }

    private Socket connect() throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            return socket;
        } catch (IOException failed) {
            socket.close();
            throw failed;
        }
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
