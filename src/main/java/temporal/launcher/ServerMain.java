/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.launcher;

import temporal.server.jetty.ExperimentServer;

public final class ServerMain {
    public static void main(String[] args) {
        try (var runtime = new RuntimeOptions("server", args)) {
            new ExperimentServer(runtime).run();
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
