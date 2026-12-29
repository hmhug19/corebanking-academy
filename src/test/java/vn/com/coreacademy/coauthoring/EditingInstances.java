package vn.com.coreacademy.coauthoring;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import vn.com.coreacademy.CoreAcademyApplication;

/** Hai instance backend thật trên cùng một DB, và trang giả nói chuyện với chúng qua WebSocket thật. */
class EditingInstances {
    private static final Duration PATIENCE = Duration.ofSeconds(10);
    private static final List<String> SHARED = List.of("spring.datasource.url", "spring.datasource.username",
        "spring.datasource.password", "app.jwt.secret", "app.storage.s3.endpoint", "app.storage.s3.access-key",
        "app.storage.s3.secret-key", "app.knowledge.worker.poll-interval", "app.learning.course-index.poll-interval",
        "app.learning.path-task.poll-interval", "app.assistant.generation.poll-interval",
        "app.knowledge.storage-dir", "app.assessment.auto-submit-interval",
        "app.assessment.auto-submit-initial-delay", "app.assistant.external.enabled", "app.email-reminder.enabled",
        "app.email-reminder.smtp.host", "app.email-reminder.poll-interval");

    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newHttpClient();
    private final String[] settings;
    private final ConfigurableApplicationContext[] running = new ConfigurableApplicationContext[2];

    EditingInstances(Environment shared, ObjectMapper json, String... extra) {
        this.json = json;
        List<String> values = new ArrayList<>(List.of("--server.port=0", "--server.address=127.0.0.1",
            "--app.cors.origins=http://lms.test"));
        SHARED.forEach(key -> values.add("--" + key + "=" + shared.getRequiredProperty(key)));
        values.addAll(List.of(extra));
        settings = values.toArray(String[]::new);
        CompletableFuture.allOf(CompletableFuture.runAsync(() -> start(0)), CompletableFuture.runAsync(() -> start(1)))
            .join();
    }

    void start(int instance) {
        running[instance] = new SpringApplicationBuilder(CoreAcademyApplication.class)
            .run(Stream.concat(Stream.of(settings), Stream.of("--app.scorm.player-port=" + freePort()))
                .toArray(String[]::new));
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    void stop(int instance) {
        running[instance].close();
    }

    void stopAll() {
        stop(0);
        stop(1);
    }

    <T> T bean(int instance, Class<T> type) {
        return running[instance].getBean(type);
    }

    String url(int instance, String path) {
        return "http://127.0.0.1:" + ((ServletWebServerApplicationContext) running[instance]).getWebServer().getPort()
            + path;
    }

    Page open(int instance, String ticket) {
        return open(instance, ticket, "http://lms.test");
    }

    Page open(int instance, String ticket, String origin) {
        Page page = new Page();
        try {
            page.socket = http.newWebSocketBuilder().header("Origin", origin).buildAsync(URI.create(
                url(instance, "/api/v1/courses/editing/socket?ticket=" + ticket).replace("http://", "ws://")), page)
                .join();
        } catch (CompletionException exception) {
            throw new IllegalStateException("handshake refused", exception.getCause());
        }
        return page;
    }

    /** Một trang của trình soạn. */
    class Page implements WebSocket.Listener {
        private final LinkedBlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        private volatile boolean deaf;
        private WebSocket socket;

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                try {
                    inbox.add(json.readTree(partial.toString()));
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
                partial.setLength(0);
            }
            return listen(webSocket);
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            return listen(webSocket);
        }

        private CompletionStage<?> listen(WebSocket webSocket) {
            if (!deaf) {
                webSocket.request(1);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int status, String reason) {
            closed.complete(status);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }

        void say(Object message) {
            try {
                socket.sendText(json.writeValueAsString(message), true).join();
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }

        /** Tin đầu tiên khớp; các tin không khớp bị bỏ qua như trang thật bỏ qua tin nó không cần. */
        JsonNode next(String type, Predicate<JsonNode> matches) {
            long deadline = System.nanoTime() + PATIENCE.toNanos();
            List<JsonNode> skipped = new ArrayList<>();
            while (true) {
                JsonNode message;
                try {
                    message = inbox.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException exception) {
                    throw new IllegalStateException(exception);
                }
                if (message == null) {
                    throw new AssertionError("No '" + type + "' message; got " + skipped);
                }
                if (type.equals(message.path("t").asText()) && matches.test(message)) {
                    return message;
                }
                skipped.add(message);
            }
        }

        JsonNode next(String type) {
            return next(type, message -> true);
        }

        int closeStatus() {
            return closed.orTimeout(PATIENCE.toMillis(), TimeUnit.MILLISECONDS).join();
        }

        boolean open() {
            return !closed.isDone();
        }

        /** Dọn dẹp cuối test; trên máy chậm, máy chủ có thể đã ngắt trang này trước vì im lặng quá 3 giây. */
        void close() {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").exceptionally(alreadyClosed -> socket).join();
        }

        /** Máy bị gập: không trả lời ping nữa nhưng cũng không đóng. */
        void fallSilent() {
            deaf = true;
        }
    }
}
