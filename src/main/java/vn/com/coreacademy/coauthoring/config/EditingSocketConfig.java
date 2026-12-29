package vn.com.coreacademy.coauthoring.config;

import java.util.Arrays;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import vn.com.coreacademy.coauthoring.constants.EditingLimits;
import vn.com.coreacademy.coauthoring.web.EditingSocketHandler;

@Configuration
@EnableWebSocket
@EnableConfigurationProperties(EditingProperties.class)
public class EditingSocketConfig implements WebSocketConfigurer {
    private final EditingSocketHandler handler;
    private final String[] origins;

    public EditingSocketConfig(EditingSocketHandler handler, @Value("${app.cors.origins}") String origins) {
        this.handler = handler;
        this.origins = Arrays.stream(origins.split(",")).map(String::trim).toArray(String[]::new);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, EditingLimits.SOCKET_PATH).setAllowedOrigins(origins).addInterceptors(handler);
    }
}
