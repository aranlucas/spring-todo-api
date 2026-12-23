package com.aranlucas.todo.todo;

import jakarta.validation.constraints.NotNull;

public record UpdateTodoRequest(@NotNull Boolean completed) {}
