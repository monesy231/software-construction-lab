package edu.hitsz.network;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class ServerConfigTest {
    @Test
    public void parsesHostInputWithoutSubstitutingTheEmulatorDefault() {
        assertEquals("192.168.1.25", ServerConfig.parseHost("  192.168.1.25  "));
        assertEquals("rank.example.org", ServerConfig.parseHost("https://rank.example.org/api"));
        assertNull(ServerConfig.parseHost("bad host name"));
        assertNull(ServerConfig.parseHost("192.168.1.999"));
        assertNull(ServerConfig.parseHost("rank.example.org:8080"));
    }

    @Test
    public void usesUnbracketedIpv6ForSocketsAndBracketedIpv6ForHttp() {
        String host = "fd12:3456::1";
        assertEquals(host, ServerConfig.parseHost(host));
        assertEquals(host, ServerConfig.parseHost("http://[fd12:3456::1]/api"));
        assertEquals("http://[fd12:3456::1]:8080", ServerConfig.buildHttpBaseUrl(host, 8080));
        assertNull(ServerConfig.parseHost("http://[fd12:3456::1]:8080"));
        assertNull(ServerConfig.parseHost("[rank.example.org]"));
    }
}
