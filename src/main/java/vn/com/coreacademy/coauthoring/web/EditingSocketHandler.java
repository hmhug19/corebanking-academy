package vn.com.coreacademy.coauthoring.web;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.dto.EditingAccess;
import vn.com.coreacademy.coauthoring.service.EditingRooms;
import vn.com.coreacademy.coauthoring.service.EditingTickets;
import vn.com.coreacademy.common.exception.BusinessException;

/** Đổi vé thành danh tính ở handshake rồi chuyển tin cho {@link EditingRooms}. Không ghi vé hay URI vào log. */
@Component
@RequiredArgsConstructor
public class EditingSocketHandler extends TextWebSocketHandler implements HandshakeInterceptor {
    private static final String ACCESS = "editingAccess";
    private static final String CONNECTION = "editingConnection";

    private final EditingTickets tickets;
    private final EditingRooms rooms;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler,
                                   Map<String, Object> attributes) {
        String ticket = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
        try {
            attributes.put(ACCESS, tickets.take(ticket));
            return true;
        } catch (BusinessException | AccessDeniedException exception) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler,
                               Exception exception) {
        // Không có gì để dọn: vé đã bị xóa khi đổi.
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(EditingLimits.MESSAGE_BYTES);
        session.getAttributes().put(CONNECTION,
            rooms.connect(session, (EditingAccess) session.getAttributes().get(ACCESS)));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        rooms.receive(connection(session), message.getPayload());
    }

    @Override
    protected void handlePongMessage(WebSocketSession session, PongMessage message) {
        rooms.heard(connection(session));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        rooms.disconnect(connection(session));
    }

    private static String connection(WebSocketSession session) {
        return (String) session.getAttributes().getOrDefault(CONNECTION, "");
    }
}
