package eionet.xmlconv.jobExecutor.scriptExecution.services.fme;

import com.fasterxml.jackson.annotation.JsonValue;

public enum FmeJobStatus {
    QUEUED,
    RUNNING,
    CANCELLED,
    FAILURE,
    SUCCESS;

    @JsonValue
    public String toValue() {
        return name().toLowerCase();
    }

    public static FmeJobStatus fromString(String value) {
        if (value == null) {
            return null;
        }

        for (FmeJobStatus status : FmeJobStatus.values()) {
            if (status.name().equalsIgnoreCase(value)) {
                return status;
            }
        }
        throw new IllegalArgumentException("Unknown status: " + value);
    }

}
