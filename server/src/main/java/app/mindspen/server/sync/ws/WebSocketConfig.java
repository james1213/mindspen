package app.mindspen.server.sync.ws;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import app.mindspen.server.config.MindsPenProperties;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    public static final String PATH = "/api/v1/sync/ws";

    private final SyncWebSocketHandler handler;
    private final MindsPenProperties props;

    public WebSocketConfig(SyncWebSocketHandler handler, MindsPenProperties props) {
        this.handler = handler;
        this.props = props;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Przeglądarki wysyłają nagłówek Origin — dopuszczamy tylko własną aplikację; Android go nie wysyła.
        registry.addHandler(handler, PATH).setAllowedOrigins(props.allowedOrigins().toArray(String[]::new));
    }
}
