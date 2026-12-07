package ts.andrey.eventservice.model;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;


@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class EventFilterRequest {

    @NotNull
    private String deviceId;

    private Long fromTimestamp;

    private Long toTimestamp;

    private String type;

    private String pageToken;

}
