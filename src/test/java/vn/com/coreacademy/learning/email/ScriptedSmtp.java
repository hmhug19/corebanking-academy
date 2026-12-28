package vn.com.coreacademy.learning.email;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Máy chủ SMTP giả hỏng theo ý muốn, cho những lỗi GreenMail không tạo ra được. Chỉ nghe trên máy này. */
final class ScriptedSmtp implements AutoCloseable {
    enum Mode {
        ACCEPT, BUSY_GREETING, LOGIN_REFUSED, SENDER_REFUSED, RECIPIENT_BUSY, RECIPIENT_REFUSED, CONTENT_REFUSED,
        QUOTA_EXCEEDED, DROP_BEFORE_CONTENT, DROP_AFTER_CONTENT, HANG_AFTER_CONTENT
    }

    final AtomicInteger connections = new AtomicInteger();
    final AtomicInteger recipientsTried = new AtomicInteger();
    final List<String> accepted = new CopyOnWriteArrayList<>();
    final CountDownLatch hanging = new CountDownLatch(1);
    volatile Mode mode;
    volatile Runnable afterAccept = () -> {
    };

    private final ServerSocket server;
    private final CountDownLatch release = new CountDownLatch(1);

    ScriptedSmtp(int port, Mode mode) {
        this.mode = mode;
        try {
            server = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        Thread acceptor = new Thread(this::accept, "scripted-smtp");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    int port() {
        return server.getLocalPort();
    }

    void release() {
        release.countDown();
    }

    @Override
    public void close() {
        release();
        try {
            server.close();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                connections.incrementAndGet();
                Thread session = new Thread(() -> serve(socket), "scripted-smtp-session");
                session.setDaemon(true);
                session.start();
            } catch (IOException exception) {
                return;
            }
        }
    }

    private void serve(Socket socket) {
        try (socket; BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),
            StandardCharsets.UTF_8)); OutputStream out = socket.getOutputStream()) {
            if (mode == Mode.BUSY_GREETING) {
                reply(out, "421 try later");
                return;
            }
            reply(out, "220 scripted");
            String recipient = null;
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String command = line.toUpperCase();
                if (command.startsWith("EHLO") || command.startsWith("HELO")) {
                    reply(out, "250-scripted\r\n250 AUTH PLAIN LOGIN");
                } else if (command.startsWith("AUTH")) {
                    reply(out, mode == Mode.LOGIN_REFUSED ? "535 5.7.8 bad credentials" : "235 ok");
                } else if (command.startsWith("MAIL")) {
                    reply(out, mode == Mode.SENDER_REFUSED ? "550 5.7.1 sender refused" : "250 ok");
                } else if (command.startsWith("RCPT")) {
                    recipient = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
                    recipientsTried.incrementAndGet();
                    reply(out, mode == Mode.RECIPIENT_BUSY ? "451 4.7.1 try later"
                        : mode == Mode.RECIPIENT_REFUSED ? "550 5.1.1 no such user" : "250 ok");
                } else if (command.startsWith("DATA")) {
                    if (mode == Mode.DROP_BEFORE_CONTENT) {
                        return;
                    }
                    reply(out, "354 go ahead");
                    while (!".".equals(in.readLine())) {
                        // Đọc hết nội dung thư.
                    }
                    if (mode == Mode.DROP_AFTER_CONTENT) {
                        return;
                    }
                    if (mode == Mode.HANG_AFTER_CONTENT) {
                        hanging.countDown();
                        release.await();
                    }
                    if (mode == Mode.CONTENT_REFUSED) {
                        reply(out, "554 5.7.1 content refused");
                    } else if (mode == Mode.QUOTA_EXCEEDED) {
                        reply(out, "550 5.4.5 Daily user sending limit exceeded");
                    } else {
                        accepted.add(recipient);
                        afterAccept.run();
                        reply(out, "250 queued");
                    }
                } else if (command.startsWith("QUIT")) {
                    reply(out, "221 bye");
                    return;
                } else {
                    reply(out, "250 ok");
                }
            }
        } catch (IOException exception) {
            // Client đã đóng kết nối.
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void reply(OutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
