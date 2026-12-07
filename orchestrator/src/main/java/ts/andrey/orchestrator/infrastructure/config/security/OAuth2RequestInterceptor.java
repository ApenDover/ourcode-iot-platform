package ts.andrey.orchestrator.infrastructure.config.security;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component
public class OAuth2RequestInterceptor implements RequestInterceptor {

    private final OAuth2AuthorizedClientService clientService;

    public OAuth2RequestInterceptor(OAuth2AuthorizedClientService clientService) {
        this.clientService = clientService;
    }

    @Override
    public void apply(RequestTemplate template) {
        // пробрасываем JWT пользователя в device-service/event-service; анонимная аутентификация
        // тоже isAuthenticated() == true, поэтому проверяется именно тип токена
        final var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtToken && jwtToken.isAuthenticated()) {
            template.header("Authorization", "Bearer " + jwtToken.getToken().getTokenValue());
        }
    }

}
