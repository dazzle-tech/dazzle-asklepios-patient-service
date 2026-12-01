package com.dazzle.asklepios.integration.encounterexport;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PersistenceUnitUtil;
import jakarta.persistence.Transient;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EntityFlattenerTest {

    enum Status { ACTIVE }

    @Entity
    static class Parent {
        @Id Long id = 7L;
    }

    @Entity
    static class Child {
        @Id Long id = 9L;
        String name = "Para";
    }

    static class Audited {
        String createdBy = "dr.sami";
    }

    @Entity
    static class Record extends Audited {
        static final String CONSTANT = "x";
        @Id Long id = 1L;
        Long encounterId = 20L;
        String note = "fever";
        String empty = null;
        String blank = " ";
        Status status = Status.ACTIVE;
        Instant at = Instant.parse("2026-12-01T10:00:00Z");
        LocalDate day = LocalDate.parse("2026-12-01");
        byte[] picture = {1, 2};
        @Transient String helper = "skip";
        @ManyToOne Parent parent = new Parent();
        @OneToMany List<Child> children = List.of(new Child());
        List<String> tags = List.of("a", "b");
    }

    private final EntityFlattener flattener = flattener();

    private static EntityFlattener flattener() {
        PersistenceUnitUtil units = mock(PersistenceUnitUtil.class);
        when(units.getIdentifier(any())).thenAnswer(i -> i.getArgument(0) instanceof Parent p ? p.id : null);
        return new EntityFlattener(units);
    }

    @Test
    void keepsTheColumnsAndTurnsLinksIntoIds() {
        Map<String, Object> m = flattener.flatten(new Record());

        assertThat(m).containsEntry("id", 1L).containsEntry("encounterId", 20L).containsEntry("note", "fever")
                .containsEntry("status", "ACTIVE").containsEntry("at", "2026-12-01T10:00:00Z")
                .containsEntry("day", "2026-12-01").containsEntry("parentId", 7L)
                .containsEntry("createdBy", "dr.sami").containsEntry("tags", List.of("a", "b"));
        assertThat(m).doesNotContainKeys("empty", "blank", "picture", "helper", "CONSTANT", "children", "parent");
    }

    @Test
    void childListsOnlyWhenAsked() {
        Map<String, Object> m = flattener.flatten(new Record(), Set.of("children"));

        assertThat(m.get("children")).isEqualTo(List.of(Map.of("id", 9L, "name", "Para")));
    }
}
