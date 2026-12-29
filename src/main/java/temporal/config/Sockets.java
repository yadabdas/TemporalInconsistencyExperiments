/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal.config;

import java.io.IOException;
import java.net.*;
import java.util.*;
import static java.net.StandardSocketOptions.*;
import static jdk.net.ExtendedSocketOptions.*;

public final class Sockets {
    public static Map<String, Object> apply(Socket socket, Config.Tcp tcp) throws IOException {
        Map<String, Object> effective = new TreeMap<>();
        set(socket, effective, SO_KEEPALIVE, tcp.keepAlive());
        set(socket, effective, TCP_NODELAY, tcp.noDelay());
        set(socket, effective, SO_LINGER, tcp.lingerSeconds());
        if (tcp.receiveBytes() > 0) set(socket, effective, SO_RCVBUF, tcp.receiveBytes());
        if (tcp.sendBytes() > 0) set(socket, effective, SO_SNDBUF, tcp.sendBytes());
        if (tcp.keepIdleSeconds() > 0) set(socket, effective, TCP_KEEPIDLE, tcp.keepIdleSeconds());
        if (tcp.keepIntervalSeconds() > 0) set(socket, effective, TCP_KEEPINTERVAL, tcp.keepIntervalSeconds());
        if (tcp.keepCount() > 0) set(socket, effective, TCP_KEEPCOUNT, tcp.keepCount());
        return effective;
    }

    private static <T> void set(Socket socket, Map<String,Object> effective, SocketOption<T> key, T value)
            throws IOException {
        if (!socket.supportedOptions().contains(key)) throw new IOException("Unsupported " + key);
        socket.setOption(key, value);
        effective.put(key.name(), socket.getOption(key));
    }
}
