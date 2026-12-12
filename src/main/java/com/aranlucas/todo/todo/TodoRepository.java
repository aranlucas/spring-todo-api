package com.aranlucas.todo.todo;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface TodoRepository extends JpaRepository<Todo, Long> {

    Page<Todo> findByEmail(String email, Pageable pageable);

    Optional<Todo> findByIdAndEmail(Long id, String email);

    @Modifying
    @Query("delete from Todo t where t.id = :id and t.email = :email")
    int deleteByIdAndEmail(Long id, String email);
}
