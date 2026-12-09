package ts.andrey.orchestrator.infrastructure.adapter.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nashkod.avro.CommandExpired;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ts.andrey.orchestrator.application.service.CompensateExpiredCommandUseCase;
import ts.andrey.orchestrator.domain.command.UpdateVersionCommand;
import ts.andrey.orchestrator.infrastructure.config.messaging.KafkaConsumerConfig;

/**
 * Входной адаптер саги: router-manager-service сообщает, что команда протухла.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommandExpiredListener {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final CompensateExpiredCommandUseCase compensateExpiredCommandUseCase;

    @KafkaListener(
            topics = "${orchestrator.kafka.command-expired-topic}",
            containerFactory = KafkaConsumerConfig.SAGA_LISTENER_FACTORY,
            autoStartup = "${orchestrator.kafka.auto-startup:true}"
    )
    public void onCommandExpired(CommandExpired event) {
        if (event == null) {
            // ErrorHandlingDeserializer: битое сообщение уже залогировано, партицию не блокируем
            return;
        }
        if (!UpdateVersionCommand.TYPE.equals(event.getCommandType())) {
            log.debug("Команда {} типа {} протухла — откат для этого типа не предусмотрен",
                    event.getCommandId(), event.getCommandType());
            return;
        }
        compensateExpiredCommandUseCase.compensate(event.getCommandId(), event.getRouterSerial(),
                parsePayload(event));
    }

    static UpdateVersionCommand parsePayload(CommandExpired event) {
        try {
            return OBJECT_MAPPER.readValue(event.getPayload(), UpdateVersionCommand.class);
        } catch (JsonProcessingException ex) {
            log.warn("Payload команды {} не разобран: {}", event.getCommandId(), ex.getMessage());
            return new UpdateVersionCommand(null, null, null);
        }
    }

}
