package vn.com.coreacademy.coauthoring.service;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import vn.com.coreacademy.coauthoring.config.EditingProperties;
import vn.com.coreacademy.coauthoring.dto.BlockMark;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.dto.CursorSignal;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.coauthoring.dto.EditingPerson;
import vn.com.coreacademy.coauthoring.metrics.EditingMetrics;
import vn.com.coreacademy.coauthoring.repository.EditingRepository;
import vn.com.coreacademy.coauthoring.repository.EditingRepository.Mark;
import vn.com.coreacademy.coauthoring.repository.EditingRepository.Presence;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Change;
import vn.com.coreacademy.coauthoring.repository.LiveTextRepository.Text;
import vn.com.coreacademy.coauthoring.service.LiveTexts.News;
import vn.com.coreacademy.coauthoring.service.LiveTexts.Stored;
import vn.com.coreacademy.common.exception.BusinessException;
import vn.com.coreacademy.common.exception.ResponseCode;
import vn.com.coreacademy.identity.service.LearningIdentityService;
import vn.com.coreacademy.learning.dto.DraftSignal;
import vn.com.coreacademy.learning.dto.DraftSignal.Kind;

/**
 * Các trang đang nối vào instance này. Không có gì quan trọng chỉ nằm ở đây: người có mặt ở trong bảng, nội dung ở
 * API thường, nên instance chết thì trang nối sang instance khác và đọc lại là đủ.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EditingRooms {
    /** Mã đóng riêng để trang phân biệt "đăng nhập lại", "hết quyền" và "bản nháp không còn". */
    static final CloseStatus SESSION_ENDED = new CloseStatus(4401, "Phiên đăng nhập đã kết thúc");
    static final CloseStatus NOT_ALLOWED = new CloseStatus(4403, "Không còn quyền soạn khóa học");
    static final CloseStatus DRAFT_GONE = new CloseStatus(4409, "Bản nháp không còn");

    private final EditingRepository repository;
    private final EditingTickets tickets;
    private final EditingProperties properties;
    private final LearningIdentityService identity;
    private final LiveTexts texts;
    private final LiveTextRepository liveTexts;
    private final EditingMetrics metrics;
    private final ObjectMapper json;
    private final Map<String, EditingConnection> connections = new ConcurrentHashMap<>();
    /** Tên người từng có mặt: con trỏ tới vài lần một giây nên không tra DB cho từng tin. */
    private final Map<String, String> names = new ConcurrentHashMap<>();
    private final ExecutorService sender = Executors.newCachedThreadPool(threads("editing-send-"));

    /*
     * Không dùng luồng @Scheduled chung: sinh khóa học bằng AI có thể giữ luồng đó nhiều phút, còn quyền phải được
     * kiểm tra lại trong vòng một phút. Cũng không khai báo thành bean vì sẽ thay bộ lập lịch chung của Spring Boot.
     */
    private final ScheduledExecutorService clock =
        Executors.newSingleThreadScheduledExecutor(threads("editing-check-"));

    private static CustomizableThreadFactory threads(String prefix) {
        var factory = new CustomizableThreadFactory(prefix);
        factory.setDaemon(true);
        return factory;
    }

    @PostConstruct
    void start() {
        long interval = properties.checkInterval().toMillis();
        clock.scheduleWithFixedDelay(this::check, interval, interval, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        clock.shutdownNow();
        connections.values().forEach(page -> page.close(CloseStatus.GOING_AWAY));
        sender.shutdown();
    }

    // ---- trang vào, nói và ra --------------------------------------------------------------------

    /** Vào danh sách trước khi đọc version: lần lưu xảy ra ở giữa hoặc nằm trong version đó, hoặc được báo sau. */
    public String connect(WebSocketSession session, EditingAccess access) {
        var page = new EditingConnection(session, access, sender);
        connections.put(page.getId(), page);
        repository.seen(List.of(page.presence()));
        try {
            page.send(write(Map.of("t", "hello", "version", tickets.requireValid(access))));
        } catch (BusinessException | AccessDeniedException exception) {
            dismiss(page, reason(exception));
            return page.getId();
        }
        sendMarks(access.revisionId(), List.of(page));
        peopleChanged(access.revisionId());
        return page.getId();
    }

    public void receive(String id, String payload) {
        EditingConnection page = connections.get(id);
        if (page == null) {
            return;
        }
        page.heard();
        if (page.tooFast()) {
            page.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        JsonNode message;
        try {
            message = json.readTree(payload);
        } catch (JsonProcessingException exception) {
            page.close(CloseStatus.BAD_DATA);
            return;
        }
        String type = message.path("t").asText();
        if (!"edit".equals(type) && payload.length() > EditingLimits.SMALL_MESSAGE_BYTES) {
            page.close(CloseStatus.TOO_BIG_TO_PROCESS);
            return;
        }
        long block = message.path("block").asLong();
        switch (type) {
            case "at" -> {
                page.openLesson(message.path("lesson").canConvertToLong() ? message.path("lesson").asLong() : null);
                repository.seen(List.of(page.presence()));
                peopleChanged(page.getAccess().revisionId());
            }
            case "text" -> {
                page.openText(block, Math.max(0, message.path("from").asLong()));
                sendText(page.getAccess().revisionId(), block, List.of(page));
            }
            case "close" -> closeText(page, block);
            case "edit" -> edit(page, block, message);
            case "cursor" -> {
                String cursor = message.path("cursor").asText();
                if (CursorSignal.valid(cursor) && page.sent(block) != null) {
                    repository.signal(cursor(page, block, cursor));
                }
            }
            default -> log.debug("Unknown editing message ignored");
        }
    }

    private void edit(EditingConnection page, long block, JsonNode message) {
        long seq = message.path("seq").asLong();
        Stored stored;
        try {
            stored = texts.store(page.getAccess(), block, message.path("document").asText(),
                message.path("schema").asInt(),
                message.path("change").binaryValue());
        } catch (IOException exception) {
            page.close(CloseStatus.BAD_DATA);
            return;
        } catch (BusinessException | AccessDeniedException exception) {
            dismiss(page, reason(exception));
            return;
        }
        String reason = stored.refusal() == null ? null : stored.refusal().name().toLowerCase(Locale.ROOT);
        if (reason == null) {
            metrics.changeStored();
        } else {
            metrics.refused(reason);
        }
        page.send(write(reason == null
            ? Map.of("t", "stored", "block", block, "seq", seq, "number", stored.number())
            : Map.of("t", "refused", "block", block, "seq", seq, "reason", reason)));
    }

    private void closeText(EditingConnection page, long block) {
        if (page.sent(block) != null) {
            page.closeText(block);
            repository.signal(cursor(page, block, ""));
        }
    }

    private static CursorSignal cursor(EditingConnection page, long block, String cursor) {
        return new CursorSignal(page.getAccess().revisionId(), block, page.getId(), page.getAccess().userId(), cursor);
    }

    public void heard(String id) {
        EditingConnection page = connections.get(id);
        if (page != null) {
            page.heard();
        }
    }

    public void disconnect(String id) {
        EditingConnection page = connections.remove(id);
        if (page != null) {
            page.openTexts().forEach(block -> closeText(page, block));
            repository.left(id);
            peopleChanged(page.getAccess().revisionId());
        }
    }

    private void peopleChanged(Long revisionId) {
        repository.signal(new DraftSignal(Kind.PEOPLE, revisionId, 0));
    }

    // ---- tin từ PostgreSQL -----------------------------------------------------------------------

    void received(DraftSignal signal) {
        List<EditingConnection> room = room(signal.revisionId());
        if (room.isEmpty()) {
            return;
        }
        switch (signal.kind()) {
            case SAVED -> {
                String message = write(Map.of("t", "saved", "version", signal.number()));
                room.forEach(page -> page.send(message));
            }
            case PEOPLE -> sendPeople(signal.revisionId(), room);
            case MARKS -> sendMarks(signal.revisionId(), room);
            case TEXT -> sendText(signal.revisionId(), signal.number(), room);
            case PUBLISHED -> published(signal.revisionId(), room);
        }
    }

    void received(CursorSignal signal) {
        List<EditingConnection> others = room(signal.revisionId()).stream()
            .filter(page -> page.sent(signal.blockId()) != null && !page.getId().equals(signal.connectionId()))
            .toList();
        if (!others.isEmpty()) {
            String name = names.computeIfAbsent(signal.userId(),
                user -> identity.fullNames(List.of(user)).getOrDefault(user, ""));
            String message = write(Map.of("t", "cursor", "block", signal.blockId(), "from", signal.connectionId(),
                "name", name, "cursor", signal.cursor()));
            others.forEach(page -> page.send(message));
        }
    }

    private void published(long revisionId, List<EditingConnection> room) {
        String publisher = repository.publisher(revisionId).orElse("");
        String name = identity.fullNames(List.of(publisher)).getOrDefault(publisher, "");
        for (EditingConnection page : room) {
            page.send(write(Map.of("t", "published", "name", name,
                "me", publisher.equals(page.getAccess().userId()))));
            page.closeAfterSending(DRAFT_GONE);
            disconnect(page.getId());
        }
    }

    /** Gửi phần mỗi trang còn thiếu. Đọc một lần từ số thấp nhất cho mọi trang của instance này. */
    private void sendText(long revisionId, long block, List<EditingConnection> pages) {
        OptionalLong lowest = pages.stream().map(page -> page.sent(block)).filter(Objects::nonNull)
            .mapToLong(Long::longValue).min();
        if (lowest.isEmpty()) {
            return;
        }
        long since = lowest.getAsLong();
        Optional<News> found = texts.after(revisionId, block, since);
        if (found.isEmpty()) {
            pages.stream().filter(page -> page.sent(block) != null).forEach(page -> {
                page.closeText(block);
                page.send(write(Map.of("t", "text", "block", block, "gone", true)));
            });
            return;
        }
        News news = found.get();
        pages.forEach(page -> page.deliver(block, since, news.text().lastNumber(), from -> text(news, from)));
    }

    private String text(News news, long from) {
        Text text = news.text();
        Map<String, Object> message = new HashMap<>(Map.of("t", "text", "block", text.blockId(),
            "document", text.documentId(), "number", text.lastNumber(), "html", text.htmlNumber(),
            "schema", text.schemaVersion(), "changes", news.changes().stream()
                .filter(change -> change.number() > from).map(Change::change).toList()));
        if (text.htmlProblem() != null) {
            message.put("problem", text.htmlProblem());
        }
        if (news.state() != null && from < text.stateNumber()) {
            message.put("state", news.state());
        }
        return write(message);
    }

    /** Vừa nối lại được với kênh thông báo: có thể đã lỡ tin nên mọi trang đọc lại. */
    void resync() {
        String message = write(Map.of("t", "reload"));
        connections.values().forEach(page -> page.send(message));
        connections.values().stream().map(page -> page.getAccess().revisionId()).distinct()
            .forEach(revision -> {
                sendPeople(revision, room(revision));
                sendMarks(revision, room(revision));
                List<EditingConnection> room = room(revision);
                room.stream().flatMap(page -> page.openTexts().stream()).distinct()
                    .forEach(block -> sendText(revision, block, room));
            });
    }

    private List<EditingConnection> room(long revisionId) {
        return connections.values().stream().filter(page -> page.getAccess().revisionId() == revisionId).toList();
    }

    private void sendPeople(long revisionId, Collection<EditingConnection> room) {
        Map<String, List<Presence>> byUser = repository.present(revisionId).stream()
            .collect(Collectors.groupingBy(Presence::userId, LinkedHashMap::new, Collectors.toList()));
        Map<String, String> present = identity.fullNames(byUser.keySet());
        names.putAll(present);
        for (EditingConnection page : room) {
            List<EditingPerson> people = byUser.entrySet().stream().map(entry -> new EditingPerson(
                present.getOrDefault(entry.getKey(), ""), entry.getKey().equals(page.getAccess().userId()),
                entry.getValue().stream().map(Presence::lessonId).filter(Objects::nonNull).distinct().toList()))
                .toList();
            page.send(write(Map.of("t", "people", "people", people)));
        }
    }

    private void sendMarks(long revisionId, Collection<EditingConnection> room) {
        List<Mark> marks = repository.marks(revisionId);
        Map<String, String> holders = identity.fullNames(marks.stream().map(Mark::userId).distinct().toList());
        for (EditingConnection page : room) {
            List<BlockMark.Seen> seen = marks.stream().map(mark -> new BlockMark.Seen(mark.blockId(), mark.lessonId(),
                holders.getOrDefault(mark.userId(), ""), mark.userId().equals(page.getAccess().userId()))).toList();
            page.send(write(Map.of("t", "marks", "marks", seen)));
        }
    }

    // ---- kiểm tra định kỳ ------------------------------------------------------------------------

    void check() {
        try {
            for (EditingConnection page : connections.values()) {
                checkOne(page);
            }
            if (!connections.isEmpty()) {
                repository.seen(connections.values().stream().map(EditingConnection::presence).toList());
            }
            measure();
            repository.removeSilent(properties.silenceTimeout()).forEach(this::peopleChanged);
            repository.removeExpiredMarks()
                .forEach(revision -> repository.signal(new DraftSignal(Kind.MARKS, revision, 0)));
        } catch (RuntimeException exception) {
            // Lần kiểm tra sau chạy lại; ném ra thì bộ lập lịch dừng hẳn và quyền không còn được kiểm tra.
            log.warn("Editing channel check failed: {}", exception.getClass().getSimpleName());
        }
    }

    private void measure() {
        List<EditingAccess> open = connections.values().stream().map(EditingConnection::getAccess).toList();
        metrics.connected(open.stream().map(EditingAccess::userId).toList(),
            open.stream().map(EditingAccess::revisionId).toList());
        metrics.oldestUnsaved(liveTexts.oldestUnsaved());
    }

    private void checkOne(EditingConnection page) {
        if (page.silentLongerThan(properties.silenceTimeout().toNanos())) {
            dismiss(page, CloseStatus.GOING_AWAY);
            return;
        }
        try {
            tickets.requireValid(page.getAccess());
            page.ping();
            // Trình duyệt không cho trang thấy ping, nên cần một tin thường để trang biết kênh còn sống.
            page.send(write(Map.of("t", "beat")));
        } catch (BusinessException | AccessDeniedException exception) {
            dismiss(page, reason(exception));
        } catch (RuntimeException exception) {
            log.warn("Editing access could not be checked; closing one connection");
            dismiss(page, CloseStatus.SERVER_ERROR);
        }
    }

    /** Coi như đã rời đi ngay: máy đã mất mạng không trả lời lệnh đóng. */
    private void dismiss(EditingConnection page, CloseStatus status) {
        page.close(status);
        disconnect(page.getId());
    }

    private static CloseStatus reason(RuntimeException exception) {
        if (exception instanceof BusinessException business) {
            return ResponseCode.UNAUTHORIZED == business.getResponseCode() ? SESSION_ENDED : DRAFT_GONE;
        }
        return NOT_ALLOWED;
    }

    private String write(Object message) {
        try {
            return json.writeValueAsString(message);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
