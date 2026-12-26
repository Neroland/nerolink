package za.co.neroland.nerolink.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Map history shares the bulk budget with map tiles, also on servers whose config file predates it. */
class BulkRoutesTest {

    private static final List<String> TILES_AND_HISTORY = List.of("neromaps/tiles", "neromaps/history");

    @Test
    void oldDefaultCountsAsTheCurrentOne() {
        assertEquals(TILES_AND_HISTORY, NeroLinkConfig.parseBulkRoutes("neromaps/tiles"));
        assertEquals(TILES_AND_HISTORY, NeroLinkConfig.parseBulkRoutes("neromaps/tiles,neromaps/history"));
    }

    @Test
    void anOwnersOwnValueIsKept() {
        assertEquals(List.of(), NeroLinkConfig.parseBulkRoutes(""));
        assertEquals(List.of("neromaps/history"), NeroLinkConfig.parseBulkRoutes("neromaps/history"));
        assertEquals(List.of("core/energy", "neromaps/tiles"),
                NeroLinkConfig.parseBulkRoutes(" core/energy , NeroMaps/Tiles "));
    }
}
