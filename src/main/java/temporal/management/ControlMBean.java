/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.management;

public interface ControlMBean {
    String getConfiguration();
    long getVersion();
    String[] getSupportedAttributes();
    String getStatistics();
    void validate(String json) throws Exception;
    void replace(String json) throws Exception;
}
