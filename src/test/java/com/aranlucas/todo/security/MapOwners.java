package com.aranlucas.todo.security;

import java.nio.file.*;
import java.sql.*;
import java.util.*;

final class MapOwners {
    public static void main(String[] args) throws Exception {
        boolean apply = Arrays.equals(args, new String[] {"--apply"});
        if (args.length != 0 && !apply)
            throw new IllegalArgumentException("Expected --apply or no arguments");
        var env = System.getenv();
        var lines = Files.readAllLines(Path.of(env.get("TODO_MAPPING_FILE")));
        var allowed = SecurityConfig.owners(env.getOrDefault("TODO_OWNER_SUBS", ""));
        try (var db =
                DriverManager.getConnection(
                        env.get("SPRING_DATASOURCE_URL"),
                        env.get("SPRING_DATASOURCE_USERNAME"),
                        env.get("SPRING_DATASOURCE_PASSWORD"))) {
            int rows = run(db, lines, allowed, apply);
            System.out.println((apply ? "Mapped " : "Would map ") + rows + " todos");
        }
    }

    static int run(Connection db, List<String> lines, Set<String> allowed, boolean apply)
            throws SQLException {
        var mapping = new HashMap<String, String>();
        var targets = new HashSet<String>();
        for (var line : lines) {
            var pair = line.split("\t", -1);
            if (pair.length != 2 || pair[0].isBlank() || !allowed.contains(pair[1]))
                throw new IllegalArgumentException(
                        "Expected legacy email and allowlisted subject separated by a tab");
            if (mapping.put(pair[0], pair[1]) != null || !targets.add(pair[1]))
                throw new IllegalArgumentException("Duplicate or conflicting owner mapping");
        }
        db.setAutoCommit(false);
        try {
            var unused = new HashSet<>(mapping.keySet());
            try (var query = db.createStatement();
                    var rows =
                            query.executeQuery(
                                    "select email,owner_sub from todos where email is not null for update")) {
                while (rows.next()) {
                    var email = rows.getString(1);
                    unused.remove(email);
                    var target = mapping.get(email);
                    if (target == null)
                        throw new IllegalArgumentException("Legacy owner missing from mapping");
                    if (rows.getString(2) != null && !target.equals(rows.getString(2)))
                        throw new IllegalArgumentException(
                                "Existing subject conflicts with mapping");
                }
            }
            if (!unused.isEmpty())
                throw new IllegalArgumentException("Mapped owner missing from database");
            int count = 0;
            try (var update =
                    db.prepareStatement(
                            "update todos set owner_sub=? where email=? and owner_sub is null")) {
                for (var pair : mapping.entrySet()) {
                    update.setString(1, pair.getValue());
                    update.setString(2, pair.getKey());
                    count += update.executeUpdate();
                }
            }
            if (apply) db.commit();
            else db.rollback();
            return count;
        } catch (SQLException | RuntimeException failure) {
            db.rollback();
            throw failure;
        }
    }
}
