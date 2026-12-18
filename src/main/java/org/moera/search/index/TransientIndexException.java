package org.moera.search.index;

import org.springframework.core.NestedExceptionUtils;

public class TransientIndexException extends RuntimeException {

    public TransientIndexException(Throwable cause) {
        super(
            "Transient error while connecting the OpenSearch index: " + NestedExceptionUtils.getMostSpecificCause(cause),
            cause
        );
    }

}
