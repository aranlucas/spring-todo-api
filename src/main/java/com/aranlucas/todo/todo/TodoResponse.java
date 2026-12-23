package com.aranlucas.todo.todo;

public record TodoResponse(Long id, String content, boolean completed) {

    static TodoResponse from(Todo todo) {
        return new TodoResponse(todo.getId(), todo.getContent(), todo.isCompleted());
    }
}
