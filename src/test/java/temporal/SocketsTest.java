/*
 * Copyright 2026 https://github.com/yadabdas
 * SPDX-License-Identifier: Apache-2.0
 */

package temporal;

import org.junit.jupiter.api.Test;
import temporal.config.*;
import java.net.*;
import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.util.List;
import static jdk.net.ExtendedSocketOptions.*;
import static org.junit.jupiter.api.Assertions.*;

class SocketsTest {
    @Test void readbackOnPlainAndChannelSockets() throws Exception {
        try (var socket = new Socket(); var channel = SocketChannel.open()) {
            for (Socket s : List.of(socket, channel.socket())) {
                var options = new Config.Tcp(true, false, 1, 8192, 8192, 0, 0, 0);
                var effective = Sockets.apply(s, options);
                assertEquals(true, effective.get("SO_KEEPALIVE"));
                assertEquals(false, effective.get("TCP_NODELAY"));
                assertEquals(s.getSoLinger(), effective.get("SO_LINGER"));
                assertEquals(s.getReceiveBufferSize(), effective.get("SO_RCVBUF"));
                assertEquals(s.getSendBufferSize(), effective.get("SO_SNDBUF"));
                var extended = new Config.Tcp(true, true, -1, 0, 0, 60, 10, 3);
                if (s.supportedOptions().containsAll(List.of(TCP_KEEPIDLE, TCP_KEEPINTERVAL, TCP_KEEPCOUNT))) {
                    var actual = Sockets.apply(s, extended);
                    assertEquals(s.getOption(TCP_KEEPIDLE), actual.get("TCP_KEEPIDLE"));
                    assertEquals(s.getOption(TCP_KEEPINTERVAL), actual.get("TCP_KEEPINTERVAL"));
                    assertEquals(s.getOption(TCP_KEEPCOUNT), actual.get("TCP_KEEPCOUNT"));
                } else assertThrows(IOException.class, () -> Sockets.apply(s, extended));
            }
        }
    }
}
