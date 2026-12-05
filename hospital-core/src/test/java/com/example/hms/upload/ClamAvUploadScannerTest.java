package com.example.hms.upload;

import com.example.hms.health.ClamAvHealthIndicator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The clamd client and scanner against a clamd stand-in on a loopback socket
 * ({@link FakeClamd}): the INSTREAM framing, the clean and infected answers,
 * a silent clamd, the stream limit, an unreachable clamd, and the health check.
 */
@DisplayName("ClamAV: uploads are streamed to clamd and its answer becomes a verdict")
class ClamAvUploadScannerTest {

    private static final int TIMEOUT_MS = 500;
    private static final long LIMIT = 256 * 1024;

    private FakeClamd clamd;

    @AfterEach
    void stop() throws IOException {
        if (clamd != null) {
            clamd.close();
        }
    }

    private ClamAvUploadScanner scanner(long clientLimit) {
        return new ClamAvUploadScanner(new ClamAvClient(clamd.host(), clamd.port(), TIMEOUT_MS, clientLimit));
    }

    private static UploadScanner.Upload upload(byte[] bytes) {
        return new UploadScanner.Upload(null, "application/pdf", bytes.length, () -> new ByteArrayInputStream(bytes));
    }

    @Test
    @DisplayName("a clean file is CLEAN, and clamd received exactly its bytes")
    void clean() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, LIMIT);
        byte[] bytes = new byte[100_000];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }

        assertThat(scanner(LIMIT).scan(upload(bytes))).isEqualTo(UploadScanner.Verdict.CLEAN);
        assertThat(clamd.lastStream()).isEqualTo(bytes);
    }

    @Test
    @DisplayName("a file carrying the EICAR test string is INFECTED")
    void infected() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, LIMIT);
        byte[] bytes = FakeClamd.eicar();

        assertThat(scanner(LIMIT).scan(upload(bytes))).isEqualTo(UploadScanner.Verdict.INFECTED);
    }

    @Test
    @DisplayName("the signature clamd names is read from its reply")
    void signatureOfTheReply() {
        ClamAvClient.Reply reply = new ClamAvClient.Reply("stream: Eicar-Test-Signature FOUND");

        assertThat(reply.infected()).isTrue();
        assertThat(reply.clean()).isFalse();
        assertThat(reply.signature()).isEqualTo("Eicar-Test-Signature");
        assertThat(new ClamAvClient.Reply("stream: OK").clean()).isTrue();
    }

    @Test
    @DisplayName("a clamd that does not answer in time is an error, never a verdict")
    void timeout() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SILENT, LIMIT);
        ClamAvUploadScanner scanner = scanner(LIMIT);
        UploadScanner.Upload upload = upload("plain text".getBytes(StandardCharsets.US_ASCII));

        long started = System.nanoTime();
        assertThatThrownBy(() -> scanner.scan(upload)).isInstanceOf(SocketTimeoutException.class);
        assertThat((System.nanoTime() - started) / 1_000_000).as("bounded by the timeout").isLessThan(5_000);
    }

    @Test
    @DisplayName("an error reply is an error, never a verdict")
    void errorReply() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.ERROR, LIMIT);
        ClamAvUploadScanner scanner = scanner(LIMIT);
        UploadScanner.Upload upload = upload(new byte[] {1, 2, 3});

        assertThatThrownBy(() -> scanner.scan(upload)).isInstanceOf(IOException.class)
            .isNotInstanceOf(ClamAvClient.ScanLimitExceededException.class);
    }

    @Test
    @DisplayName("a file longer than the stream limit is refused before any connection")
    void oversizeIsRefusedUpFront() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, LIMIT);
        ClamAvUploadScanner scanner = scanner(1024);
        UploadScanner.Upload upload = upload(new byte[2048]);

        assertThatThrownBy(() -> scanner.scan(upload)).isInstanceOf(ClamAvClient.ScanLimitExceededException.class);
        assertThat(clamd.connections()).isZero();
    }

    @Test
    @DisplayName("a stream longer than it said is cut at the limit")
    void oversizeStreamIsCut() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, LIMIT);
        ClamAvUploadScanner scanner = scanner(1024);
        byte[] bytes = new byte[4096];
        UploadScanner.Upload understated = new UploadScanner.Upload(null, "application/pdf", 10,
            () -> new ByteArrayInputStream(bytes));

        assertThatThrownBy(() -> scanner.scan(understated))
            .isInstanceOf(ClamAvClient.ScanLimitExceededException.class);
    }

    @Test
    @DisplayName("clamd's own StreamMaxLength refusal is read as too long")
    void clamdStreamLimitReply() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, 1024);
        ClamAvUploadScanner scanner = scanner(LIMIT);
        UploadScanner.Upload upload = upload(new byte[8 * 1024]);

        assertThatThrownBy(() -> scanner.scan(upload)).isInstanceOf(ClamAvClient.ScanLimitExceededException.class);
    }

    @Test
    @DisplayName("an unreachable clamd is an error")
    void unreachable() throws IOException {
        int closedPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            closedPort = probe.getLocalPort();
        }
        ClamAvUploadScanner scanner = new ClamAvUploadScanner(new ClamAvClient("127.0.0.1", closedPort, TIMEOUT_MS,
            LIMIT));
        UploadScanner.Upload upload = upload(new byte[] {1});

        assertThatThrownBy(() -> scanner.scan(upload)).isInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("PING and VERSION, and the health check reads the version")
    void pingVersionAndHealth() throws IOException {
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, LIMIT);
        ClamAvUploadScanner scanner = scanner(LIMIT);

        assertThat(scanner.client().ping()).isTrue();
        assertThat(scanner.client().version()).startsWith("ClamAV ");
        Health up = new ClamAvHealthIndicator(scanner).health();
        assertThat(up.getStatus()).isEqualTo(Status.UP);
        assertThat(up.getDetails()).containsEntry("reachable", true);

        clamd.mode(FakeClamd.Mode.SILENT);
        Health silent = new ClamAvHealthIndicator(scanner).health();
        assertThat(silent.getStatus()).as("never DOWN: the overall health is the deploy check")
            .isEqualTo(Status.UNKNOWN);
        assertThat(silent.getDetails()).containsEntry("reachable", false);
    }

    @Test
    @DisplayName("with no scanner configured the health check says so")
    void healthWithoutScanner() {
        Health none = new ClamAvHealthIndicator(new NoOpUploadScanner()).health();

        assertThat(none.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(none.getDetails()).containsEntry("configured", false);
    }

    @Test
    @DisplayName("the client refuses a configuration it cannot use")
    void configuration() {
        assertThatThrownBy(() -> new ClamAvClient(" ", 3310, 1000, LIMIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClamAvClient("clamav", 0, 1000, LIMIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClamAvClient("clamav", 3310, 0, LIMIT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClamAvClient("clamav", 3310, 1000, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("the scanner is chosen by CLAMAV_HOST: none without it, ClamAV with it")
    void scannerChoice() {
        UploadScanConfig config = new UploadScanConfig();

        UploadScanner none = config.uploadScanner("", 3310, 1000, "25MB");
        assertThat(none).isInstanceOf(NoOpUploadScanner.class);
        assertThat(none.enforced()).isFalse();

        UploadScanner clamAv = config.uploadScanner("clamav.railway.internal", 3310, 1000, "25MB");
        assertThat(clamAv).isInstanceOf(ClamAvUploadScanner.class);
        assertThat(clamAv.enforced()).isTrue();
        assertThat(((ClamAvUploadScanner) clamAv).client().streamMaxBytes()).isEqualTo(25L * 1024 * 1024);
    }
}
