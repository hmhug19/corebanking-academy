package vn.com.coreacademy.coauthoring.service;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.LongFunction;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.coauthoring.repository.EditingRepository.Presence;

/**
 * Một trang đang mở bản nháp. Tin gửi đi xếp hàng riêng cho từng trang và được đẩy ở luồng khác: một máy nhận chậm
 * không được làm chậm luồng đang báo tin cho mọi người.
 */
@Slf4j
class EditingConnection {
    private static final long SECOND_NANOS = 1_000_000_000L;

    @Getter
    private final String id = UUID.randomUUID().toString();
    @Getter
    private final EditingAccess access;
    private final WebSocketSession session;
    private final Executor sender;
    private final Queue<WebSocketMessage<?>> outbox = new ArrayDeque<>();
    private int waitingChars;
    private boolean sending;
    private CloseStatus last;
    private volatile Long lessonId;
    /** Các văn bản trang đang mở và số thay đổi cuối đã gửi cho nó. */
    private final Map<Long, Long> texts = new ConcurrentHashMap<>();
    private volatile long heardAt = System.nanoTime();
    private long windowStart = System.nanoTime();
    private int inWindow;

    EditingConnection(WebSocketSession session, EditingAccess access, Executor sender) {
        this.session = session;
        this.access = access;
        this.sender = sender;
    }

    Presence presence() {
        return new Presence(id, access.revisionId(), access.userId(), lessonId);
    }

    void openLesson(Long lesson) {
        lessonId = lesson;
    }

    void openText(long block, long number) {
        texts.put(block, number);
    }

    void closeText(long block) {
        texts.remove(block);
    }

    Set<Long> openTexts() {
        return Set.copyOf(texts.keySet());
    }

    /** Số cuối đã gửi cho trang, hoặc null khi trang không mở văn bản này. */
    Long sent(long block) {
        return texts.get(block);
    }

    /**
     * Gửi phần từ số trang đã có tới số {@code to}. Đổi số và xếp hàng là một việc: hai luồng đảo thứ tự hai tin thì
     * trang tưởng đã có đủ và lưu một HTML thiếu chữ. Bỏ qua khi tin không bắt đầu từ chỗ trang đang có.
     */
    synchronized void deliver(long block, long since, long to, LongFunction<String> message) {
        Long from = texts.get(block);
        if (from != null && from >= since && from <= to) {
            texts.put(block, to);
            send(message.apply(from));
        }
    }

    void heard() {
        heardAt = System.nanoTime();
    }

    boolean silentLongerThan(long nanos) {
        return System.nanoTime() - heardAt > nanos;
    }

    /** Một cửa sổ một giây là đủ: mục đích là chặn trang lỗi lặp vô hạn, không phải đo chính xác. */
    boolean tooFast() {
        long now = System.nanoTime();
        if (now - windowStart > SECOND_NANOS) {
            windowStart = now;
            inWindow = 0;
        }
        return ++inWindow > EditingLimits.MESSAGES_PER_SECOND;
    }

    void ping() {
        send(new PingMessage(), 0);
    }

    void send(String text) {
        send(new TextMessage(text), text.length());
    }

    private void send(WebSocketMessage<?> message, int chars) {
        synchronized (outbox) {
            waitingChars += chars;
            if (waitingChars > EditingLimits.OUTBOUND_CHARS) {
                outbox.clear();
                close(CloseStatus.SESSION_NOT_RELIABLE);
                return;
            }
            outbox.add(message);
            if (sending) {
                return;
            }
            sending = true;
        }
        sender.execute(this::drain);
    }

    private void drain() {
        while (true) {
            WebSocketMessage<?> next;
            synchronized (outbox) {
                next = outbox.poll();
                if (next == null) {
                    sending = false;
                    if (last != null) {
                        close(last);
                    }
                    return;
                }
                if (next instanceof TextMessage text) {
                    waitingChars -= text.getPayloadLength();
                }
            }
            try {
                session.sendMessage(next);
            } catch (IOException | IllegalStateException exception) {
                log.debug("Editing connection {} is gone", id);
                close(CloseStatus.SERVER_ERROR);
                return;
            }
        }
    }

    /** Đóng sau khi mọi tin đang xếp hàng đã đi. */
    void closeAfterSending(CloseStatus status) {
        synchronized (outbox) {
            last = status;
            if (sending) {
                return;
            }
        }
        close(status);
    }

    void close(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException exception) {
            log.debug("Editing connection {} already closed", id);
        }
    }
}
