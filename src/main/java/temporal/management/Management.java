/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.management;

import javax.management.*;
import javax.management.remote.*;
import javax.management.remote.rmi.*;
import java.lang.management.ManagementFactory;
import java.net.*;
import java.rmi.registry.*;
import java.rmi.server.*;
import java.util.Map;

public final class Management implements AutoCloseable {
    private final MBeanServer beans = ManagementFactory.getPlatformMBeanServer();
    private final ObjectName name = new ObjectName("temporal:type=Control");
    private final Registry registry;
    private final JMXConnectorServer connector;
    private final JMXServiceURL url;

    public Management(int port, Control control) throws Exception {
        System.setProperty("java.rmi.server.hostname", "127.0.0.1");
        int[] bound = {port};
        RMIServerSocketFactory local = p -> {
            var server = new ServerSocket(p, 50, InetAddress.getByName("127.0.0.1"));
            bound[0] = server.getLocalPort();
            return server;
        };
        registry = LocateRegistry.createRegistry(port, null, local);
        String host = "127.0.0.1:" + bound[0];
        url = new JMXServiceURL("service:jmx:rmi://" + host + "/jndi/rmi://" + host + "/jmxrmi");
        beans.registerMBean(control, name);
        connector = JMXConnectorServerFactory.newJMXConnectorServer(url,
                Map.of(RMIConnectorServer.RMI_SERVER_SOCKET_FACTORY_ATTRIBUTE, local), beans);
        connector.start();
    }

    public String url() { return url.toString(); }
    public void close() throws Exception {
        try { connector.stop(); }
        finally {
            UnicastRemoteObject.unexportObject(registry, true);
            beans.unregisterMBean(name);
        }
    }
}
