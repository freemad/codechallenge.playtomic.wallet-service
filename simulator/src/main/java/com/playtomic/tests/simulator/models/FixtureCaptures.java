package com.playtomic.tests.simulator.models;

import com.playtomic.tests.common.utils.UuidV7Generator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.ResponseEntity;

/** One provider's outstanding full refunds; bounded by its admitted orders. */
public final class FixtureCaptures {
    private final Set<String> refundable = ConcurrentHashMap.newKeySet();

    public String collect() {
        String id = UuidV7Generator.generate().toString();
        refundable.add(id);
        return id;
    }

    public ResponseEntity<Map<String, String>> refund(String id) {
        return refundable.remove(id) ? ResponseEntity.ok(Map.of("id", id, "status", "REFUNDED"))
                : ResponseEntity.notFound().build();
    }
}
