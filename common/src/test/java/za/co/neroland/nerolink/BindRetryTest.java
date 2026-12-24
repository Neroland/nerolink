package za.co.neroland.nerolink;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import za.co.neroland.nerolink.http.HttpBridgeServer;

class BindRetryTest {

    @Test
    void backsOffThreeTimesThenGivesUp() {
        assertEquals(2, BindRetry.delaySeconds(0));
        assertEquals(5, BindRetry.delaySeconds(1));
        assertEquals(10, BindRetry.delaySeconds(2));
        assertEquals(0, BindRetry.delaySeconds(3));
    }

    /** The retry relies on this: a failed bind is recognised and leaves the same server object able to bind later. */
    @Test
    @Timeout(30)
    void bindsOnceTheBusyPortIsFree() throws Exception {
        HttpBridgeServer server = new HttpBridgeServer(null);
        int port;
        try (ServerSocket holder = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = holder.getLocalPort();
            Exception failure = assertThrows(Exception.class, () -> server.start("127.0.0.1", port, null));
            assertTrue(NeroLinkBridge.isAddressInUse(failure));
        }
        try {
            assertDoesNotThrow(() -> server.start("127.0.0.1", port, null));
        } finally {
            server.stop();
        }
    }
}
