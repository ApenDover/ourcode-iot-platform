package ts.andrey.orchestrator.infrastructure.config.security;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Запрос пользователя — пробрасываем его JWT в device-service/event-service.
 * Фоновая работа (компенсация протухших команд из Kafka) пользователя не имеет — идёт под
 * сервисным аккаунтом orchestrator (client_credentials, токен кэшируется до истечения).
 */
public class OAuth2RequestInterceptor implements RequestInterceptor {

    public static final String SERVICE_REGISTRATION_ID = "orchestrator-service";

    private static final String AUTHORIZATION = "Authorization";

    private final OAuth2AuthorizedClientManager authorizedClientManager;

    public OAuth2RequestInterceptor(OAuth2AuthorizedClientManager authorizedClientManager) {
        this.authorizedClientManager = authorizedClientManager;
    }

    @Override
    public void apply(RequestTemplate template) {
        // анонимная аутентификация тоже isAuthenticated() == true, поэтому проверяется именно тип токена
        final var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtToken && jwtToken.isAuthenticated()) {
            template.header(AUTHORIZATION, "Bearer " + jwtToken.getToken().getTokenValue());
            return;
        }
        final var client = authorizedClientManager.authorize(OAuth2AuthorizeRequest
                .withClientRegistrationId(SERVICE_REGISTRATION_ID)
                .principal(SERVICE_REGISTRATION_ID)
                .build());
        if (client != null) {
            template.header(AUTHORIZATION, "Bearer " + client.getAccessToken().getTokenValue());
        }
    }

}
