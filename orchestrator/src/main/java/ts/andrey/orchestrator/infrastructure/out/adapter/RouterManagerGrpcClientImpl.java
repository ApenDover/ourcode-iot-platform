package ts.andrey.orchestrator.infrastructure.out.adapter;

import io.grpc.ManagedChannel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ts.andrey.orchestrator.infrastructure.out.port.grpc.RouterManagerGrpcClient;
import ts.andrey.routermanager.Roma;
import ts.andrey.routermanager.RouterManagerServiceGrpc;

import java.util.concurrent.TimeUnit;

@Component
public class RouterManagerGrpcClientImpl implements RouterManagerGrpcClient {

    private final RouterManagerServiceGrpc.RouterManagerServiceBlockingStub blockingStub;
    private final long deadlineMs;

    public RouterManagerGrpcClientImpl(
            ManagedChannel managedChannel,
            @Value("${orchestrator.integration.router-manager.deadline-ms:5000}") long deadlineMs
    ) {
        this.blockingStub = RouterManagerServiceGrpc.newBlockingStub(managedChannel);
        this.deadlineMs = deadlineMs;
    }

    public Roma.SendCommandResponse sendCommand(Roma.SendCommandRequest request) {
        return stub().sendCommand(request);
    }

    public Roma.PollCommandsResponse pollCommands(Roma.PollCommandsRequest request) {
        return stub().pollCommands(request);
    }

    public Roma.AckCommandResponse ackCommand(Roma.AckCommandRequest request) {
        return stub().ackCommand(request);
    }

    /**
     * Дедлайн задаётся на каждый вызов: без него блокирующий stub ждёт ответа бесконечно.
     */
    private RouterManagerServiceGrpc.RouterManagerServiceBlockingStub stub() {
        return blockingStub.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS);
    }

}
