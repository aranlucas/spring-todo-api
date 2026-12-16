package com.aranlucas.todo.security;

import static org.assertj.core.api.Assertions.*;

import java.sql.DriverManager;
import java.util.*;
import org.junit.jupiter.api.Test;

class MapOwnersTests {
    @Test
    void validatesBeforeApplyingAndCanRepeat() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:mapping");
                var sql = db.createStatement()) {
            sql.execute("create table todos(email varchar, owner_sub varchar)");
            sql.execute("insert into todos values ('old',null),('another',null),(null,'new')");
            var owners = Set.of("one", "two");
            var mapping = List.of("old\tone", "another\ttwo");
            assertThatThrownBy(() -> MapOwners.run(db, List.of("old\tone"), owners, true))
                    .hasMessageContaining("missing");
            assertThatThrownBy(() ->
                            MapOwners.run(db, List.of("old\tone", "another\tone"), owners, true))
                    .hasMessageContaining("conflict");
            assertThatThrownBy(() -> MapOwners.run(db, mapping, Set.of("one"), true))
                    .hasMessageContaining("allowlist");
            assertThat(MapOwners.run(db, mapping, owners, false)).isEqualTo(2);
            assertThat(MapOwners.run(db, mapping, owners, true)).isEqualTo(2);
            assertThat(MapOwners.run(db, mapping, owners, true)).isZero();
            assertThatThrownBy(() ->
                            MapOwners.run(db, List.of("old\ttwo", "another\tone"), owners, true))
                    .hasMessageContaining("conflict");
        }
    }
}
