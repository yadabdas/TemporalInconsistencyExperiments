/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.launcher;

import temporal.client.apache.ApacheClient;
import java.io.*;
import java.util.*;
import java.util.concurrent.Future;

public final class ClientMain {
    public static void main(String[] args) {
        try (var runtime = new RuntimeOptions("client", args);
             var client = new ApacheClient(runtime)) {
            int count = runtime.number("count", 1);
            int concurrency = runtime.number("concurrency", 1);
            if (concurrency < 1) throw new IllegalArgumentException("Invalid concurrency");
            runtime.ready(0, client::close);
            if (count == 0) {
                var input = new BufferedReader(new InputStreamReader(System.in));
                while (input.readLine() != null) client.submit();
            } else {
                Deque<Future<?>> pending = new ArrayDeque<>();
                for (long i = 0; count < 0 || i < count; i++) {
                    if (pending.size() == concurrency) pending.remove().get();
                    if (i > 0) Thread.sleep(runtime.number("intervalMs", 0));
                    pending.add(client.submit());
                }
                for (var request : pending) request.get();
            }
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
