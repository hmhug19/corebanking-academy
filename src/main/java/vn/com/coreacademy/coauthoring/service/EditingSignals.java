package vn.com.coreacademy.coauthoring.service;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import vn.com.coreacademy.coauthoring.dto.CursorSignal;
import vn.com.coreacademy.learning.dto.DraftSignal;

/**
 * Nghe thông báo của PostgreSQL bằng đúng một kết nối riêng cho mỗi instance. Không mượn từ pool: LISTEN gắn với kết
 * nối, mà kết nối trong pool được trả lại và thay định kỳ.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class EditingSignals implements SmartLifecycle {
    private static final int WAIT_MILLIS = 15_000;
    private static final int RETRY_MILLIS = 1_000;
    private static final int PROBE_SECONDS = 5;

    private final DataSourceProperties database;
    private final EditingRooms rooms;
    private volatile Thread listener;

    @Override
    public void start() {
        listener = new Thread(this::listen, "editing-signals");
        listener.setDaemon(true);
        listener.start();
    }

    @Override
    public void stop() {
        Thread running = listener;
        listener = null;
        if (running != null) {
            running.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return listener != null;
    }

    private boolean active() {
        return Thread.currentThread() == listener;
    }

    private void listen() {
        while (active()) {
            try (Connection connection = open(); Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(PROBE_SECONDS);
                statement.execute("LISTEN " + DraftSignal.CHANNEL);
                rooms.resync();
                receive(connection.unwrap(PGConnection.class), statement);
            } catch (SQLException exception) {
                if (active()) {
                    log.warn("Editing signals lost, reconnecting: SQL state {}", exception.getSQLState());
                    pause();
                }
            }
        }
    }

    private Connection open() throws SQLException {
        var settings = new Properties();
        settings.setProperty("user", database.determineUsername());
        settings.setProperty("password", database.determinePassword());
        settings.setProperty("ApplicationName", "coreacademy-editing");
        settings.setProperty("tcpKeepAlive", "true");
        return DriverManager.getConnection(database.determineUrl(), settings);
    }

    private void receive(PGConnection connection, Statement statement) throws SQLException {
        while (active()) {
            PGNotification[] notifications = connection.getNotifications(WAIT_MILLIS);
            if (notifications == null || notifications.length == 0) {
                // Lâu không có tin thì hỏi thử: đường mạng đứt im lặng không tự báo lỗi.
                statement.execute("select 1");
                continue;
            }
            for (PGNotification notification : notifications) {
                deliver(notification.getParameter());
            }
        }
    }

    private void deliver(String payload) {
        try {
            CursorSignal.decode(payload).ifPresentOrElse(rooms::received,
                () -> DraftSignal.decode(payload).ifPresent(rooms::received));
        } catch (RuntimeException exception) {
            log.warn("Editing signal was not delivered: {}", exception.getClass().getSimpleName());
        }
    }

    private void pause() {
        try {
            Thread.sleep(RETRY_MILLIS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
