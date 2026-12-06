package com.example.hms.service.support;

import com.example.hms.payload.dto.medication.DrugInteractionDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.utility.DrugDisplayNames;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/** Names are read from the national catalogue, without rewriting the interaction or its edit fields. */
@Component
@RequiredArgsConstructor
public class DrugInteractionNames {
    private final MedicationCatalogItemRepository catalogue;

    public List<DrugInteractionDTO> apply(List<DrugInteractionDTO> rows) {
        var codes = rows.stream().flatMap(row -> Stream.of(row.getDrug1Code(), row.getDrug2Code()))
            .filter(Objects::nonNull).distinct().toList();
        if (codes.isEmpty()) return rows;
        Map<String, String> names = new HashMap<>();
        for (var item : catalogue.findActivePlatformByRxnormCodeIn(codes)) {
            String name = DrugDisplayNames.forReader(item);
            if (name != null) names.putIfAbsent(item.getRxnormCode(), name);
        }
        for (var row : rows) {
            // An unmatched code keeps its recorded name: do not invent clinical catalogue content.
            row.setDisplayDrug1Name(names.getOrDefault(row.getDrug1Code(), row.getDrug1Name()));
            row.setDisplayDrug2Name(names.getOrDefault(row.getDrug2Code(), row.getDrug2Name()));
        }
        return rows;
    }

    public DrugInteractionDTO apply(DrugInteractionDTO row) {
        return apply(List.of(row)).getFirst();
    }
}
