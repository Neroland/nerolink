package za.co.neroland.nerolink.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;

import org.junit.jupiter.api.Test;

/** Relay origins typed without a scheme, or with one the HTTP client refuses, never throw. */
class RelayRegistrarTest {

    @Test
    void bareHostGetsHttps() {
        assertEquals("https://relay.example.net", RelayRegistrar.normalizeOrigin(" relay.example.net "));
        assertEquals("http://localhost:8080", RelayRegistrar.normalizeOrigin("http://localhost:8080"));
        assertEquals("", RelayRegistrar.normalizeOrigin(null));
        assertEquals("", RelayRegistrar.normalizeOrigin("   "));
    }

    @Test
    void onlyHttpUrisWithAHostPass() {
        assertTrue(RelayRegistrar.isHttpUri(URI.create("https://relay.example.net/register")));
        assertTrue(RelayRegistrar.isHttpUri(URI.create("HTTP://localhost:8080/register")));
        assertFalse(RelayRegistrar.isHttpUri(URI.create("relay.example.net/register")));
        assertFalse(RelayRegistrar.isHttpUri(URI.create("ftp://relay.example.net/register")));
        assertFalse(RelayRegistrar.isHttpUri(URI.create("file:///register")));
    }

    @Test
    void unusableOriginFailsWithoutThrowing() {
        RelayRegistrar.Result result = RelayRegistrar.register("ftp://relay.example.net", "World", "test").join();
        assertFalse(result.ok());
        assertEquals(RelayRegistrar.Failure.UNREACHABLE, result.failure());
    }
}
