package ru.tsarin.api;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.tsarin.batch.BatchService;
import ru.tsarin.batch.CreatedBatch;
import ru.tsarin.batch.StoredBatch;
import ru.tsarin.batch.VerificationResult;

import java.net.URI;
import java.sql.SQLException;
import java.util.Optional;

@RestController
@RequestMapping("/api/batches")
public class BatchController {

    private final BatchService service;

    public BatchController(BatchService service) {
        this.service = service;
    }

    @PostMapping(consumes = "text/csv", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CreatedBatch> create(@RequestBody Optional<String> csv) throws SQLException {
        var batch = service.create(csv.orElse(""));
        return ResponseEntity.created(URI.create("/api/batches/" + batch.id())).body(batch);
    }

    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public StoredBatch get(@PathVariable long id) throws SQLException {
        return service.get(id);
    }

    @PostMapping(path = "/{id}/verify", consumes = "text/csv", produces = MediaType.APPLICATION_JSON_VALUE)
    public VerificationResult verify(@PathVariable long id, @RequestBody Optional<String> csv) throws SQLException {
        return service.verify(id, csv.orElse(""));
    }
}
