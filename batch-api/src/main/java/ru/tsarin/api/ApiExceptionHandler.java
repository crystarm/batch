package ru.tsarin.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import ru.tsarin.batch.BatchNotFoundException;
import ru.tsarin.csv.BatchTooLargeException;
import ru.tsarin.csv.InvalidCsvException;
import ru.tsarin.merkle.InvalidMerkleResponseException;
import ru.tsarin.merkle.MerkleUnavailableException;

import java.sql.SQLException;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(BatchNotFoundException.class)
    ProblemDetail batchNotFound(BatchNotFoundException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, error.getMessage());
    }

    @ExceptionHandler(InvalidCsvException.class)
    ProblemDetail invalidCsv(InvalidCsvException error) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
        problem.setProperty("lineNumber", error.lineNumber());
        return problem;
    }

    @ExceptionHandler(BatchTooLargeException.class)
    ProblemDetail batchTooLarge(BatchTooLargeException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, error.getMessage());
    }

    @ExceptionHandler(MerkleUnavailableException.class)
    ProblemDetail merkleUnavailable() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Merkle service is unavailable");
    }

    @ExceptionHandler(InvalidMerkleResponseException.class)
    ProblemDetail invalidMerkleResponse() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Invalid response from Merkle service");
    }

    @ExceptionHandler(SQLException.class)
    ProblemDetail databaseError(SQLException error) {
        logger.error("Batch storage failed, SQL state: " + error.getSQLState());
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Batch storage failed");
    }
}
