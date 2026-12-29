package com.example.demo.web;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

class ApiExceptionAdviceTest {
    private final ApiExceptionAdvice advice = new ApiExceptionAdvice();
    @Test void databaseFailureCannotExposeDriverMessage() {
        var response = advice.databaseError(new DataAccessResourceFailureException("jdbc:mysql://internal-host/password"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().toString()).doesNotContain("jdbc:","internal-host","password");
    }
    @Test void duplicateStateConflictIsSafe() {
        var response = advice.duplicate(new DuplicateKeyException("SQL table confidential"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().toString()).doesNotContain("SQL","confidential");
    }
    @Test void overloadedExecutorHasControlledResponse() {
        var response = advice.busy(new TaskRejectedException("threadpool internal queue info"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().toString()).doesNotContain("threadpool");
    }
}
