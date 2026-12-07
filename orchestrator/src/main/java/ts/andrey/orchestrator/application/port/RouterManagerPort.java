package ts.andrey.orchestrator.application.port;

public interface RouterManagerPort {

    /**
     * @return id созданной команды
     */
    String sendCommand(String deviceId, String commandType, Object payload);

}
