package com.dazzle.asklepios.integration.encounterexport;

import com.dazzle.asklepios.client.setup.ActiveIngredientClient;
import com.dazzle.asklepios.client.setup.AllergenClient;
import com.dazzle.asklepios.client.setup.BrandMedicationClient;
import com.dazzle.asklepios.client.setup.MedicationCategoryClassClient;
import com.dazzle.asklepios.client.setup.dto.ActiveIngredientDTO;
import com.dazzle.asklepios.client.setup.dto.BrandMedicationSetupDTO;
import com.dazzle.asklepios.client.setup.dto.SetupNameDTO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SetupNamesTest {

    private final ActiveIngredientClient ingredients = mock(ActiveIngredientClient.class);
    private final BrandMedicationClient brands = mock(BrandMedicationClient.class);
    private final AllergenClient allergens = mock(AllergenClient.class);
    private final MedicationCategoryClassClient classes = mock(MedicationCategoryClassClient.class);
    private final SetupNames names = new SetupNames(ingredients, brands, allergens, classes);

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void putsTheNameBesideEachIdAndKeepsTheId() {
        when(ingredients.getActiveIngredient(5171L)).thenReturn(new ActiveIngredientDTO(5171L, "metFORMIN HCL", false));
        when(brands.getBrandMedication(58L)).thenReturn(
                new BrandMedicationSetupDTO(58L, "Glucophage 500mg Tab", "MED058", null, null, true, null, null, null));
        when(allergens.getAllergen(1508L)).thenReturn(new SetupNameDTO(1508L, "Polens"));
        when(classes.getMedicationCategoryClass(3L)).thenReturn(new SetupNameDTO(3L, "Penicillins"));

        Map<String, Object> medication = map("activeIngredientId", 5171L, "medicationsId", 58L, "dose", 1000, "notes", null);
        Map<String, Object> urgent = map("activeIngredientId", 5171L);
        Map<String, Object> allergy = map("allergenId", 1508L, "medicationClassId", 3L);
        Map<String, Object> message = map("clinical", map(
                "prescriptions", new ArrayList<>(List.of(map("medications", new ArrayList<>(List.of(medication))))),
                "urgentCareMedicationOrders", new ArrayList<>(List.of(urgent)),
                "allergies", new ArrayList<>(List.of(allergy))));

        names.addNames(message);

        assertThat(medication).containsEntry("activeIngredientId", 5171L)
                .containsEntry("activeIngredient", Map.of("id", 5171L, "name", "metFORMIN HCL", "highAlert", false))
                .containsEntry("brandMedication", Map.of("id", 58L, "name", "Glucophage 500mg Tab", "code", "MED058"));
        assertThat(urgent).extractingByKey("activeIngredient").extracting("name").isEqualTo("metFORMIN HCL");
        assertThat(allergy).containsEntry("allergen", Map.of("id", 1508L, "name", "Polens"))
                .containsEntry("medicationClass", Map.of("id", 3L, "name", "Penicillins"));
        verify(ingredients, times(1)).getActiveIngredient(5171L);   // asked once for the whole visit
    }

    @Test
    void aFailedLookupLeavesTheNameOut() {
        when(ingredients.getActiveIngredient(9L)).thenThrow(new RuntimeException("404"));
        Map<String, Object> medication = map("activeIngredientId", 9L);

        names.addNames(map("medications", new ArrayList<>(List.of(medication))));

        assertThat(medication).containsOnlyKeys("activeIngredientId");
    }
}
