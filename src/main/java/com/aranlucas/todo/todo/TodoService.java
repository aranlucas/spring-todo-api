package com.aranlucas.todo.todo;

import java.util.Optional;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TodoService {

    private final TodoRepository todoRepository;

    public TodoService(TodoRepository todoRepository) {
        this.todoRepository = todoRepository;
    }

    @Transactional(readOnly = true)
    public Slice<Todo> findAll(String ownerSub, Pageable pageable) {
        return todoRepository.findByOwnerSub(ownerSub, pageable);
    }

    @Transactional
    @CachePut(cacheNames = "todosBySub", key = "{#result.ownerSub, #result.id}")
    public Todo create(String content, String ownerSub) {
        return todoRepository.save(new Todo(content, ownerSub));
    }

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = "todosBySub", key = "{#ownerSub, #id}")
    public Optional<Todo> findById(Long id, String ownerSub) {
        return todoRepository.findByIdAndOwnerSub(id, ownerSub);
    }

    @Transactional
    @CachePut(cacheNames = "todosBySub", key = "{#ownerSub, #id}")
    public Todo setCompleted(Long id, String ownerSub, boolean completed) {
        Todo todo =
                todoRepository
                        .findByIdAndOwnerSub(id, ownerSub)
                        .orElseThrow(() -> new TodoNotFoundException(id));
        todo.setCompleted(completed);
        return todo;
    }

    @Transactional
    @CacheEvict(cacheNames = "todosBySub", key = "{#ownerSub, #id}")
    public void deleteById(Long id, String ownerSub) {
        if (todoRepository.deleteByIdAndOwnerSub(id, ownerSub) == 0) {
            throw new TodoNotFoundException(id);
        }
    }
}
