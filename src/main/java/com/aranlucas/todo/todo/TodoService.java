package com.aranlucas.todo.todo;

import java.util.Optional;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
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
        // Without a unique last key, todos with equal sort values can move between pages.
        var sort = pageable.getSort().and(Sort.by("id"));
        return todoRepository.findByOwnerSub(
                ownerSub, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort));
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

    // Evict instead of put: overlapping requests can reach the cache in a different order than they
    // committed, and a late put would bring back an older state.
    @Transactional
    @CacheEvict(cacheNames = "todosBySub", key = "{#ownerSub, #id}")
    public Todo setCompleted(Long id, String ownerSub, boolean completed) {
        if (todoRepository.setCompletedByIdAndOwnerSub(id, ownerSub, completed) == 0) {
            throw new TodoNotFoundException(id);
        }
        return todoRepository.findByIdAndOwnerSub(id, ownerSub).orElseThrow();
    }

    @Transactional
    @CacheEvict(cacheNames = "todosBySub", key = "{#ownerSub, #id}")
    public void deleteById(Long id, String ownerSub) {
        if (todoRepository.deleteByIdAndOwnerSub(id, ownerSub) == 0) {
            throw new TodoNotFoundException(id);
        }
    }
}
