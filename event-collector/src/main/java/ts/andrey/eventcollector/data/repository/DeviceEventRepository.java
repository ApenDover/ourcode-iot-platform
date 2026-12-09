package ts.andrey.eventcollector.data.repository;

import org.springframework.data.cassandra.repository.CassandraRepository;
import ts.andrey.eventcollector.data.entity.DeviceEventEntity;
import ts.andrey.eventcollector.data.entity.DeviceEventKey;

public interface DeviceEventRepository extends CassandraRepository<DeviceEventEntity, DeviceEventKey> {

}
