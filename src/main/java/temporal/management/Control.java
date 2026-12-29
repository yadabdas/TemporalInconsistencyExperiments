/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.management;

import com.fasterxml.jackson.databind.*;
import temporal.config.Config;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.Consumer;

public final class Control implements ControlMBean {
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    private final AtomicReference<Config> current;
    private final Supplier<String> stats;
    private final Consumer<Config> published;

    public Control(Config initial, Supplier<String> stats, Consumer<Config> published) {
        this.published = published;
        current = new AtomicReference<>(initial);
        this.stats = stats;
        published.accept(initial);
    }

    public Config snapshot() { return current.get(); }
    public String getConfiguration() { return mapper.valueToTree(snapshot()).toString(); }
    public long getVersion() { return snapshot().version(); }
    public String getStatistics() { return stats.get(); }
    public String[] getSupportedAttributes() {
        List<String> names = new ArrayList<>();
        mapper.valueToTree(snapshot()).properties().forEach(entry -> {
            if (entry.getValue().isObject())
                entry.getValue().fieldNames().forEachRemaining(field -> names.add(entry.getKey() + "." + field));
            else names.add(entry.getKey());
        });
        return names.toArray(String[]::new);
    }

    private Config checked(String json) throws Exception {
        Config next = mapper.readValue(json, Config.class);
        Config old = snapshot();
        if (next.version() <= old.version()) throw new IllegalArgumentException("Version must increase");
        if (!old.reactor().equals(next.reactor()))
            throw new IllegalArgumentException("Reactor settings require restart");
        if (!old.telemetry().equals(next.telemetry()))
            throw new IllegalArgumentException("Telemetry settings require restart");
        return next;
    }

    public void validate(String json) throws Exception { checked(json); }
    public synchronized void replace(String json) throws Exception {
        Config next = checked(json);
        current.set(next);
        published.accept(next);
    }
}
