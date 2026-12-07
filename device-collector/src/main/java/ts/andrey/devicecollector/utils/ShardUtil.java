package ts.andrey.devicecollector.utils;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import ts.andrey.devicecollector.config.ShardingSphereConfig;

@Slf4j
@UtilityClass
public class ShardUtil {

    public int getShardNumByString(String deviceId, int shardNum) {
        // остаток берётся до abs: Math.abs(Integer.MIN_VALUE) отрицателен; формула совпадает с algorithmExpression
        return Math.abs(deviceId.hashCode() % shardNum);
    }

    public String getShardNameByString(String deviceId, int shardNum) {
        int shard = getShardNumByString(deviceId, shardNum);
        return ShardingSphereConfig.SHARD_NAME + "-" + shard;
    }

}
