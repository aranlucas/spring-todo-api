package com.aranlucas.todo.todo;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TodoRepository extends JpaRepository<Todo, Long> {

    Page<Todo> findByOwnerSub(String ownerSub, Pageable pageable);

    Optional<Todo> findByIdAndOwnerSub(Long id, String ownerSub);

    @Modifying
    @Query("delete from Todo t where t.id = :id and t.ownerSub = :ownerSub")
    int deleteByIdAndOwnerSub(Long id, String ownerSub);
}
