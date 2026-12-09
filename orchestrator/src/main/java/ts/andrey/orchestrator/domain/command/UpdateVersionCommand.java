package ts.andrey.orchestrator.domain.command;

/**
 * Payload команды UPDATE_VERSION для router-manager-service. Вместе с целевой версией в команде
 * едет всё, что нужно для отката: если команда протухнет, router-manager вернёт payload
 * в событии command-expired, и сагу можно компенсировать без отдельного хранилища состояния.
 *
 * @param targetVersion версия, которую должен поставить роутер
 * @param prevVersion   версия до обновления — на неё откатываемся
 * @param rollbackEtag  etag устройства после шага A саги (UPDATING); откат проходит только с ним
 */
public record UpdateVersionCommand(String targetVersion, String prevVersion, Long rollbackEtag) {

    public static final String TYPE = "UPDATE_VERSION";

    public boolean canRollback() {
        return prevVersion != null && rollbackEtag != null;
    }

}
