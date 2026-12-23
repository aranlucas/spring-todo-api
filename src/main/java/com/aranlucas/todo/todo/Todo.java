package com.aranlucas.todo.todo;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.io.Serial;
import java.io.Serializable;

@Entity
@Table(name = "todos")
public class Todo implements Serializable {

    @Serial private static final long serialVersionUID = 1L;

    @Id @GeneratedValue private Long id;

    @Column(nullable = false, length = TodoLimits.CONTENT_MAX_LENGTH)
    private String content;

    @Column(nullable = false, length = TodoLimits.OWNER_SUB_MAX_LENGTH)
    private String ownerSub;

    @Column(nullable = false)
    private boolean completed;

    protected Todo() {}

    public Todo(String content, String ownerSub) {
        this.content = content;
        this.ownerSub = ownerSub;
    }

    public Long getId() {
        return id;
    }

    public String getContent() {
        return content;
    }

    public boolean isCompleted() {
        return completed;
    }

    void setCompleted(boolean completed) {
        this.completed = completed;
    }

    public String getOwnerSub() {
        return ownerSub;
    }
}
