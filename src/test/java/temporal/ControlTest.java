/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import org.junit.jupiter.api.Test;
import temporal.management.*;
import temporal.config.Config;
import javax.management.*;
import javax.management.remote.*;
import static org.junit.jupiter.api.Assertions.*;

class ControlTest {
    @Test void reactorIntervalMustBePositive() {
        assertEquals(1000, Config.defaults().reactor().selectIntervalMs());
        assertThrows(IllegalArgumentException.class, () -> new Config.Reactor(0));
        assertThrows(IllegalArgumentException.class, () -> new Config.Reactor(-1));
    }

    @Test void atomicUpdatesThroughJmx() throws Exception {
        var control = new Control(Config.defaults(), () -> "stats", config -> {});
        try (var service = new Management(0, control);
             var client = JMXConnectorFactory.connect(new JMXServiceURL(service.url()))) {
            var remote = JMX.newMBeanProxy(client.getMBeanServerConnection(),
                    new ObjectName("temporal:type=Control"), ControlMBean.class);
            String next = remote.getConfiguration().replace("\"version\":1", "\"version\":2");
            remote.validate(next);
            assertEquals(1, remote.getVersion());
            remote.replace(next);
            assertEquals(2, control.getVersion());
            assertThrows(Exception.class, () -> remote.replace(next));
            assertThrows(Exception.class, () -> remote.replace("{}"));
            String third = next.replace("\"version\":2", "\"version\":3");
            assertThrows(Exception.class, () -> remote.replace(third.replace("\"maxTotal\":20", "\"maxTotal\":0")));
            assertThrows(Exception.class, () -> remote.replace(third.replace("\"metrics\":true", "\"metrics\":false")));
            String changed = third.replace("\"selectIntervalMs\":1000", "\"selectIntervalMs\":50");
            assertThrows(IllegalArgumentException.class, () -> remote.validate(changed));
            assertThrows(IllegalArgumentException.class, () -> remote.replace(changed));
            assertEquals(next, remote.getConfiguration());
            assertEquals("stats", remote.getStatistics());
            assertTrue(remote.getSupportedAttributes().length > 10);
        }
    }
}
