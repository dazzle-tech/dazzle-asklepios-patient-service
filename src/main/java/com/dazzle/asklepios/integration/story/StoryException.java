package com.dazzle.asklepios.integration.story;

import org.springframework.http.HttpStatus;

/** A Story run failed at one stage; the stage and a message without patient data go back to the caller. */
public class StoryException extends RuntimeException {

    private final String stage;
    private final HttpStatus status;

    public StoryException(String stage, HttpStatus status, String message) {
        super(message);
        this.stage = stage;
        this.status = status;
    }

    public String getStage() { return stage; }
    public HttpStatus getStatus() { return status; }
}
