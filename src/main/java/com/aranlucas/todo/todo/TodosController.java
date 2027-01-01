package com.aranlucas.todo.todo;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.SortDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/todos")
@Tag(name = "Todos", description = "Todo management APIs")
public class TodosController {

    private static final Set<String> SORT_PROPERTIES = Set.of("id", "content", "completed");

    private final TodoService todoService;

    public TodosController(TodoService todoService) {
        this.todoService = todoService;
    }

    @GetMapping
    @Operation(
            summary = "Retrieve all todos",
            description =
                    "Retrieve the authenticated user's todos. The zero-based page number times the"
                            + " effective page size must not exceed 2,147,483,647. Sort by id,"
                            + " content or completed; only content accepts ignorecase.")
    public Slice<TodoResponse> allTodos(
            @SortDefault(sort = "id") Pageable pageable,
            @AuthenticationPrincipal OidcUser principal) {
        // JPA accepts only int offsets, while Pageable calculates the offset as a long.
        if (pageable.getOffset() > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page offset is too large");
        }
        for (Sort.Order order : pageable.getSort()) {
            if (!SORT_PROPERTIES.contains(order.getProperty())
                    || order.isIgnoreCase() && !order.getProperty().equals("content")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported sort");
            }
        }
        return todoService
                .findAll(principal.getIdToken().getSubject(), pageable)
                .map(TodoResponse::from);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Create a new todo",
            description = "Create a todo for the authenticated user")
    public TodoResponse newTodo(
            @Valid @RequestBody CreateTodoRequest request,
            @AuthenticationPrincipal OidcUser principal) {
        return TodoResponse.from(
                todoService.create(request.content(), principal.getIdToken().getSubject()));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a todo", description = "Get one of the authenticated user's todos")
    public TodoResponse getTodo(
            @PathVariable Long id, @AuthenticationPrincipal OidcUser principal) {
        return todoService
                .findById(id, principal.getIdToken().getSubject())
                .map(TodoResponse::from)
                .orElseThrow(() -> new TodoNotFoundException(id));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Complete or reopen a todo")
    public TodoResponse updateTodo(
            @PathVariable Long id,
            @Valid @RequestBody UpdateTodoRequest request,
            @AuthenticationPrincipal OidcUser principal) {
        return TodoResponse.from(
                todoService.setCompleted(
                        id, principal.getIdToken().getSubject(), request.completed()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            summary = "Delete a todo",
            description = "Delete one of the authenticated user's todos")
    public void deleteTodo(@PathVariable Long id, @AuthenticationPrincipal OidcUser principal) {
        todoService.deleteById(id, principal.getIdToken().getSubject());
    }
}
