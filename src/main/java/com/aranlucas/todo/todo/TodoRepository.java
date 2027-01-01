package com.aranlucas.todo.todo;

import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TodoRepository extends JpaRepository<Todo, Long> {

    // A Slice skips the count query, which reads every todo the owner has.
    Slice<Todo> findByOwnerSub(String ownerSub, Pageable pageable);

    Optional<Todo> findByIdAndOwnerSub(Long id, String ownerSub);

    @Modifying
    @Query("update Todo t set t.completed = :completed where t.id = :id and t.ownerSub = :ownerSub")
    int setCompletedByIdAndOwnerSub(Long id, String ownerSub, boolean completed);

    @Modifying
    @Query("delete from Todo t where t.id = :id and t.ownerSub = :ownerSub")
    int deleteByIdAndOwnerSub(Long id, String ownerSub);
}
