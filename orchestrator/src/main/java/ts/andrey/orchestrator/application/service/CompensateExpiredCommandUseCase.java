package ts.andrey.orchestrator.application.service;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ts.andrey.orchestrator.application.port.DeviceServicePort;
import ts.andrey.orchestrator.domain.command.UpdateVersionCommand;
import ts.andrey.orchestrator.domain.exception.DeviceStateConflictException;
import ts.andrey.orchestrator.domain.metrics.OrchestratorMetrics;

/**
 * Компенсация саги обновления версии, когда команда протухла в router-manager-service:
 * роутер её не забрал или не подтвердил, значит устройство не обновилось и его нужно вернуть
 * из UPDATING на прежнюю версию.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CompensateExpiredCommandUseCase {

    private final DeviceServicePort deviceServicePort;
    private final OrchestratorMetrics orchestratorMetrics;

    /**
     * Ошибки транспорта пробрасываются — событие будет обработано повторно. Конфликт (409)
     * означает, что устройство уже вышло из этого шага саги: роутер всё же успел отчитаться
     * об обновлении или откат уже выполнен, — повтор не нужен.
     */
    @Observed(name = "SagaCompensateExpiredCommand")
    public void compensate(String commandId, String deviceId, UpdateVersionCommand command) {
        if (!command.canRollback()) {
            log.warn("Команда {} устройства {} протухла, но в payload нет prevVersion/rollbackEtag — "
                    + "откат невозможен, нужен ручной разбор", commandId, deviceId);
            orchestratorMetrics.expiredCommandCompensationSkipped();
            return;
        }
        try {
            deviceServicePort.rollbackDeviceVersion(deviceId, command.prevVersion(), command.rollbackEtag());
            log.info("Команда {} протухла: устройство {} откатено на версию {}",
                    commandId, deviceId, command.prevVersion());
            orchestratorMetrics.expiredCommandCompensated();
        } catch (DeviceStateConflictException ex) {
            log.warn("Команда {} протухла, но откат устройства {} не нужен: {}",
                    commandId, deviceId, ex.getMessage());
            orchestratorMetrics.expiredCommandCompensationSkipped();
        }
    }

}
