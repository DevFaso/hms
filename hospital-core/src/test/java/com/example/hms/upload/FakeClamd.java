package com.example.hms.upload;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A clamd stand-in on a loopback socket that speaks the {@code z} commands
 * {@code INSTREAM}, {@code PING} and {@code VERSION}. It "detects" the EICAR
 * test string, which {@link #eicar()} assembles at run time from pieces so no
 * source or class file of the repository holds it whole (an antivirus on a
 * developer machine or a CI runner would quarantine it). No real malware is
 * ever used.
 */
public final class FakeClamd implements AutoCloseable {

    public enum Mode {
        /** Answers like clamd: FOUND for the EICAR string, OK otherwise. */
        SCAN,
        /** Accepts the connection and never answers. */
        SILENT,
        /** Answers an error line. */
        ERROR,
        /** Reads the command, then stops reading: the client's writes block once the buffers fill. */
        NO_READ
    }

    private final ServerSocket server;
    private final ExecutorService workers = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "fake-clamd");
        thread.setDaemon(true);
        return thread;
    });
    private final long streamMaxLength;
    private final AtomicInteger connections = new AtomicInteger();
    private final CountDownLatch closed = new CountDownLatch(1);
    private volatile Mode mode;
    private volatile byte[] lastStream;

    public FakeClamd(Mode mode, long streamMaxLength) throws IOException {
        this.mode = mode;
        this.streamMaxLength = streamMaxLength;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        workers.submit(this::acceptLoop);
    }

    /** The EICAR anti-malware test string, assembled at run time. */
    public static byte[] eicar() {
        String[] pieces = {"X5O!P%@AP[4", "\\PZX54(P^)7CC)7}", "$EIC", "AR-STANDARD-ANTI", "VIRUS-TEST-", "FILE!$H+H*"};
        StringBuilder text = new StringBuilder();
        for (String piece : pieces) {
            text.append(piece);
        }
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    public String host() {
        return server.getInetAddress().getHostAddress();
    }

    public int port() {
        return server.getLocalPort();
    }

    public void mode(Mode next) {
        this.mode = next;
    }

    public int connections() {
        return connections.get();
    }

    public byte[] lastStream() {
        return lastStream;
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                connections.incrementAndGet();
                workers.submit(() -> serve(socket));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            String command = readCommand(in);
            if (mode == Mode.NO_READ) {
                // Hold the connection open, reading nothing, until the client gives up.
                awaitClose();
                return;
            }
            if (mode == Mode.SILENT) {
                // Hold the connection open without a word until the client gives up.
                drain(in);
                return;
            }
            switch (command) {
                case "zPING" -> reply(out, "PONG");
                case "zVERSION" -> reply(out, "ClamAV 1.4.1/27480/Thu Dec  3 09:00:00 2026");
                case "zINSTREAM" -> instream(in, out);
                default -> reply(out, "UNKNOWN COMMAND");
            }
        } catch (IOException ignored) {
            // The client went away; nothing to answer.
        }
    }

    private void instream(DataInputStream in, OutputStream out) throws IOException {
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        while (true) {
            int length = in.readInt();
            if (length == 0) {
                break;
            }
            byte[] chunk = in.readNBytes(length);
            received.write(chunk);
            if (received.size() > streamMaxLength) {
                reply(out, "INSTREAM size limit exceeded. ERROR");
                return;
            }
        }
        lastStream = received.toByteArray();
        if (mode == Mode.ERROR) {
            reply(out, "stream: Can't allocate memory ERROR");
        } else if (contains(lastStream, eicar())) {
            reply(out, "stream: Eicar-Test-Signature FOUND");
        } else {
            reply(out, "stream: OK");
        }
    }

    private static String readCommand(InputStream in) throws IOException {
        ByteArrayOutputStream command = new ByteArrayOutputStream();
        int next;
        while ((next = in.read()) > 0) {
            command.write(next);
        }
        if (next < 0 && command.size() == 0) {
            throw new EOFException();
        }
        return command.toString(StandardCharsets.US_ASCII);
    }

    private void awaitClose() throws IOException {
        try {
            closed.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("stopped", interrupted);
        }
    }

    private static void drain(InputStream in) throws IOException {
        byte[] buffer = new byte[8192];
        while (in.read(buffer) >= 0) {
            // keep reading until the client closes
        }
    }

    private static void reply(OutputStream out, String line) throws IOException {
        out.write((line + "\0").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        return new String(haystack, StandardCharsets.ISO_8859_1)
            .contains(new String(needle, StandardCharsets.ISO_8859_1));
    }

    @Override
    public void close() throws IOException {
        closed.countDown();
        server.close();
        workers.shutdownNow();
    }
}
