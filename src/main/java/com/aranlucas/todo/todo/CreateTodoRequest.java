package com.aranlucas.todo.todo;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateTodoRequest(
        @Schema(description = "The text of the todo", example = "Ship the API")
                @NotBlank @Size(max = TodoLimits.CONTENT_MAX_LENGTH)
                // PostgreSQL text cannot hold a null character.
                @Pattern(regexp = "[^\\x00]*") String content) {}
