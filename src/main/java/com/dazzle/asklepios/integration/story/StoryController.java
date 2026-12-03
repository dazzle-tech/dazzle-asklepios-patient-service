package com.dazzle.asklepios.integration.story;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Story workflow. Both calls need a logged-in user ({@code /api/**}); the visit's facility is checked as well.
 * POST makes the files (a side effect, so not a GET); GET gives the prepared JSON back by its opaque id.
 */
@RestController
@RequestMapping("/api/patient")
public class StoryController {

    private final StoryService service;

    public StoryController(StoryService service) {
        this.service = service;
    }

    @PostMapping("/encounter/{id}/story")
    public ResponseEntity<StoryService.Started> start(@PathVariable Long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.run(id));
    }

    @GetMapping(value = "/story-artifacts/{artifactId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> artifact(@PathVariable String artifactId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read(artifactId));
    }

    @ExceptionHandler(StoryException.class)
    public ResponseEntity<Map<String, Object>> failed(StoryException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("stage", e.getStage());
        body.put("message", e.getMessage());
        return ResponseEntity.status(e.getStatus()).cacheControl(CacheControl.noStore()).body(body);
    }
}
