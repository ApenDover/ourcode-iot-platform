package ts.andrey.orchestrator.infrastructure.config.transport;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.micrometer.core.instrument.binder.grpc.ObservationGrpcClientInterceptor;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GrpcConfig {

    @Value("${orchestrator.integration.router-manager.host:localhost}")
    private String routerManagerHost;

    @Value("${orchestrator.integration.router-manager.port:9090}")
    private int routerManagerPort;

    @Bean
    public ManagedChannel routerManagerChannel(GrpcTraceInterceptor grpcTraceInterceptor,
                                               ObservationRegistry observationRegistry) {
        // интерсепторы вызываются в обратном порядке: сначала observation (client span + traceparent),
        // потом логирование
        return ManagedChannelBuilder
                .forAddress(routerManagerHost, routerManagerPort)
                .intercept(grpcTraceInterceptor, new ObservationGrpcClientInterceptor(observationRegistry))
                .usePlaintext()
                .build();
    }

    @Bean
    public GrpcTraceInterceptor grpcTraceInterceptor() {
        return new GrpcTraceInterceptor();
    }

}
