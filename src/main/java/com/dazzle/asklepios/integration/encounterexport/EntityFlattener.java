package com.dazzle.asklepios.integration.encounterexport;

import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PersistenceUnitUtil;
import jakarta.persistence.Transient;
import org.hibernate.proxy.HibernateProxy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns any JPA entity into a plain map of its own columns, so every field of a medical record is exported
 * without a hand-written mapping per table. A link to another entity becomes {@code <field>Id}; lists of
 * child entities are left out unless named in {@code expand}. Null and blank values are left out.
 */
final class EntityFlattener {

    private final PersistenceUnitUtil units;

    EntityFlattener(PersistenceUnitUtil units) {
        this.units = units;
    }

    Map<String, Object> flatten(Object entity) {
        return flatten(entity, Set.of());
    }

    Map<String, Object> flatten(Object entity, Set<String> expand) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (entity == null) {
            return out;
        }
        Object target = unproxy(entity);
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || Modifier.isTransient(f.getModifiers())
                        || f.isAnnotationPresent(Transient.class) || f.isSynthetic() || out.containsKey(f.getName())) {
                    continue;
                }
                Object value;
                try {
                    f.setAccessible(true);
                    value = f.get(target);
                } catch (Exception | LinkageError e) {
                    continue;
                }
                if (value == null || value instanceof byte[]
                        || (value instanceof CharSequence cs && cs.toString().isBlank())) {
                    continue;
                }
                String name = f.getName();
                if (f.isAnnotationPresent(OneToMany.class) || f.isAnnotationPresent(ManyToMany.class)
                        || f.isAnnotationPresent(ElementCollection.class)) {
                    if (expand.contains(name) && value instanceof Collection<?> children) {
                        List<Object> list = new ArrayList<>();
                        for (Object child : children) {
                            list.add(isEntity(child) ? flatten(child) : simple(child));
                        }
                        out.put(name, list);
                    }
                    continue;
                }
                if (isEntity(value)) {
                    Object id = idOf(value);
                    if (id != null && !out.containsKey(name + "Id")) {
                        out.put(name + "Id", id);
                    }
                    continue;
                }
                if (f.isAnnotationPresent(Embedded.class) || value.getClass().isAnnotationPresent(Embeddable.class)) {
                    out.put(name, flatten(value));
                    continue;
                }
                Object v = simple(value);
                if (v != null) {
                    out.put(name, v);
                }
            }
        }
        return out;
    }

    /** A value JSON can hold as is; collections and maps only when they hold no entities. */
    private Object simple(Object value) {
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean
                || value instanceof Character) {
            return value instanceof CharSequence s ? s.toString() : value;
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof TemporalAccessor || value instanceof Date || value instanceof UUID
                || value instanceof Duration) {
            return value instanceof Date d ? d.toInstant().toString() : value.toString();
        }
        if (value instanceof Collection<?> items) {
            List<Object> list = new ArrayList<>();
            for (Object item : items) {
                if (isEntity(item)) {
                    return null;
                }
                list.add(item instanceof Map || item instanceof Collection ? item : simple(item));
            }
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(this::isEntity) ? null : map;
        }
        return null;   // anything else (helpers, converters' objects) is not exported
    }

    private boolean isEntity(Object value) {
        return value instanceof HibernateProxy || (value != null && value.getClass().isAnnotationPresent(Entity.class));
    }

    private Object idOf(Object entity) {
        if (entity instanceof HibernateProxy proxy) {
            return proxy.getHibernateLazyInitializer().getIdentifier();
        }
        try {
            return units.getIdentifier(entity);
        } catch (Exception e) {
            return null;
        }
    }

    private static Object unproxy(Object entity) {
        return entity instanceof HibernateProxy proxy ? proxy.getHibernateLazyInitializer().getImplementation() : entity;
    }
}
