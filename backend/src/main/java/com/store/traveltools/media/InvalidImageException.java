package com.store.traveltools.media;

// An uploaded file that isn't accepted as an image. GlobalExceptionHandler turns the problem into the status: a
// file over the size limit is a 413, an unsupported format a 415, anything else (empty, too many pixels, not
// decodable) a 400.
public class InvalidImageException extends RuntimeException {

    public enum Problem {
        EMPTY,
        TOO_LARGE,
        UNSUPPORTED_TYPE,
        DIMENSIONS_TOO_LARGE,
        CORRUPT
    }

    private final Problem problem;

    public InvalidImageException(Problem problem, String message) {
        super(message);
        this.problem = problem;
    }

    public Problem getProblem() {
        return problem;
    }
}
