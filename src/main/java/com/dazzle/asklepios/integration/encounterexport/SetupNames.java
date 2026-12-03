package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.client.setup.ActiveIngredientClient;
import com.dazzle.asklepios.client.setup.AllergenClient;
import com.dazzle.asklepios.client.setup.BrandMedicationClient;
import com.dazzle.asklepios.client.setup.MedicationCategoryClassClient;
import com.dazzle.asklepios.client.setup.dto.ActiveIngredientDTO;
import com.dazzle.asklepios.client.setup.dto.BrandMedicationSetupDTO;
import com.dazzle.asklepios.client.setup.dto.SetupNameDTO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Puts the setup name next to each medicine and allergen id in the visit JSON, so a reader without Ask's setup
 * understands it. The ids stay as they are; the name is added beside them:
 * <pre>
 *   activeIngredientId: 5171            -&gt; activeIngredient: {id, name, highAlert}
 *   medicationsId / brandMedicationId   -&gt; brandMedication: {id, name, code}
 *   allergenId                          -&gt; allergen: {id, name}
 *   medicationClassId                   -&gt; medicationClass: {id, name}
 * </pre>
 * Each id is looked up once per visit. A lookup that fails just leaves the name out.
 */
@Component
public class SetupNames {

    private static final Logger LOG = LoggerFactory.getLogger(SetupNames.class);

    private final ActiveIngredientClient activeIngredients;
    private final BrandMedicationClient brands;
    private final AllergenClient allergens;
    private final MedicationCategoryClassClient medicationClasses;

    public SetupNames(ActiveIngredientClient activeIngredients, BrandMedicationClient brands,
                      AllergenClient allergens, MedicationCategoryClassClient medicationClasses) {
        this.activeIngredients = activeIngredients;
        this.brands = brands;
        this.allergens = allergens;
        this.medicationClasses = medicationClasses;
    }

    /** One kind of id and how to turn it into a name. */
    private record Kind(String idKey, String nameKey, Function<Long, Map<String, Object>> lookup) {}

    public void addNames(Object root) {
        Map<String, Map<Long, Map<String, Object>>> cache = new HashMap<>();
        List<Kind> kinds = List.of(
                new Kind("activeIngredientId", "activeIngredient", this::activeIngredient),
                new Kind("medicationsId", "brandMedication", this::brand),
                new Kind("brandMedicationId", "brandMedication", this::brand),
                new Kind("allergenId", "allergen", id -> named(allergens.getAllergen(id))),
                new Kind("medicationClassId", "medicationClass",
                        id -> named(medicationClasses.getMedicationCategoryClass(id))));
        walk(root, kinds, cache);
    }

    @SuppressWarnings("unchecked")
    private void walk(Object node, List<Kind> kinds, Map<String, Map<Long, Map<String, Object>>> cache) {
        if (node instanceof Map<?, ?> m) {
            new ArrayList<>(m.values()).forEach(v -> walk(v, kinds, cache));   // values may be null
            for (Kind kind : kinds) {
                if (m.get(kind.idKey()) instanceof Number n && !m.containsKey(kind.nameKey())) {
                    long id = n.longValue();
                    Map<String, Object> name = cache.computeIfAbsent(kind.nameKey(), k -> new HashMap<>())
                            .computeIfAbsent(id, k -> quietly(kind, id));
                    if (!name.isEmpty()) {
                        try {
                            ((Map<String, Object>) m).put(kind.nameKey(), name);
                        } catch (UnsupportedOperationException ignored) {
                            // read-only map: left as it is
                        }
                    }
                }
            }
        } else if (node instanceof Collection<?> c) {
            c.forEach(v -> walk(v, kinds, cache));
        }
    }

    private Map<String, Object> quietly(Kind kind, long id) {
        try {
            Map<String, Object> name = kind.lookup().apply(id);
            return name == null ? Map.of() : name;
        } catch (Exception e) {
            LOG.debug("[ENCOUNTER-EXPORT] setup name of {}={} not found: {}", kind.idKey(), id, e.getMessage());
            return Map.of();
        }
    }

    private Map<String, Object> activeIngredient(Long id) {
        ActiveIngredientDTO dto = activeIngredients.getActiveIngredient(id);
        if (dto == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", dto.id());
        m.put("name", dto.name());
        m.put("highAlert", dto.highAlert());
        m.values().removeIf(Objects::isNull);
        return m;
    }

    private Map<String, Object> brand(Long id) {
        BrandMedicationSetupDTO dto = brands.getBrandMedication(id);
        if (dto == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", dto.id());
        m.put("name", dto.name());
        m.put("code", dto.code());
        m.values().removeIf(Objects::isNull);
        return m;
    }

    private static Map<String, Object> named(SetupNameDTO dto) {
        if (dto == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", dto.id());
        m.put("name", dto.name());
        m.values().removeIf(Objects::isNull);
        return m;
    }
}
