package it.unibz.inf.ontop.action.http;

import it.unibz.inf.ontop.action.ActionPrincipal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class BearerAuthentication {
    private final List<Identity> identities;

    BearerAuthentication(Map<String, ActionPrincipal> configured) {
        if (configured.isEmpty()) {
            throw new IllegalArgumentException("At least one bearer identity is required");
        }
        var identities = new ArrayList<Identity>();
        configured.forEach((digest, principal) -> identities.add(new Identity(decodeDigest(digest), principal)));
        this.identities = List.copyOf(identities);
    }

    ActionPrincipal authenticate(List<String> headers) {
        if (headers == null || headers.size() != 1) {
            return null;
        }
        String header = headers.get(0);
        if (!header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7);
        if (!token.matches("[A-Za-z0-9_-]{43,128}")) {
            return null;
        }
        byte[] digest = sha256(token);
        ActionPrincipal principal = null;
        for (Identity identity : identities) {
            if (MessageDigest.isEqual(digest, identity.digest)) {
                principal = identity.principal;
            }
        }
        return principal;
    }

    private static byte[] decodeDigest(String hex) {
        if (!hex.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Bearer identities must use a lowercase SHA-256 digest");
        }
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }

    private static byte[] sha256(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class Identity {
        final byte[] digest;
        final ActionPrincipal principal;

        Identity(byte[] digest, ActionPrincipal principal) {
            this.digest = digest;
            this.principal = principal;
        }
    }
}
