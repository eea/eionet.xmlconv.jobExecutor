package eionet.xmlconv.jobExecutor.exceptions;

import java.io.IOException;

/**
 * Thrown when a source-file URL is refused because it is not a public http(s) address.
 */
public class UnsafeUrlException extends IOException {

    public UnsafeUrlException(String message) {
        super(message);
    }
}
