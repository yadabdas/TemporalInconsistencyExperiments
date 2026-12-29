/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.telemetry;

public record Trace(String experimentId, String requestId, String connectionId, long version) {
    public Trace connected(String id) {
        return new Trace(experimentId, requestId, id, version);
    }
}
