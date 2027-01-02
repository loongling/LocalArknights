package com.hypergryph.arknights.auth;

import com.alibaba.fastjson.JSONObject;
import com.hypergryph.arknights.core.dao.userDao;
import com.hypergryph.arknights.core.pojo.Account;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

@Component
public class BilibiliLocalAuth {
    private static final long AUTHORIZATION_LIFETIME_SECONDS = 900;
    private final AtomicReference<Grant> activeGrant = new AtomicReference<>();
    private final Clock clock;

    public BilibiliLocalAuth() {
        this(Clock.systemUTC());
    }

    BilibiliLocalAuth(Clock clock) {
        this.clock = clock;
    }

    public boolean isLoopback(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        String normalized = address.trim().toLowerCase();
        if (normalized.equals("::1") || normalized.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        String[] octets = normalized.split("\\.", -1);
        if (octets.length != 4) {
            return false;
        }
        try {
            return Integer.parseInt(octets[0]) == 127
                    && java.util.Arrays.stream(octets).allMatch(part -> {
                        int value = Integer.parseInt(part);
                        return value >= 0 && value <= 255;
                    });
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public String authorize(String localSecret, String remoteAddress) {
        if (!isLoopback(remoteAddress) || localSecret == null || localSecret.isBlank()) {
            return null;
        }

        List<Account> accounts = userDao.queryAccountBySecret(localSecret);
        if (accounts.size() != 1 || accounts.get(0).getBan() == 1L) {
            return null;
        }

        Account account = accounts.get(0);
        Instant expiresAt = clock.instant().plusSeconds(AUTHORIZATION_LIFETIME_SECONDS);
        activeGrant.set(new Grant(account.getUid(), expiresAt));
        return expiresAt.toString();
    }

    public boolean revoke(String localSecret, String remoteAddress) {
        if (!isLoopback(remoteAddress) || localSecret == null || localSecret.isBlank()) {
            return false;
        }

        Grant grant = activeGrant.get();
        if (grant == null) {
            return false;
        }
        List<Account> accounts = userDao.queryAccountByUid(grant.uid);
        if (accounts.size() != 1 || !localSecret.equals(accounts.get(0).getSecret())) {
            return false;
        }
        return activeGrant.compareAndSet(grant, null);
    }

    public LocalAccountCredential resolveLocalAccount() {
        Grant grant = activeGrant.get();
        if (grant == null) {
            return null;
        }
        if (!clock.instant().isBefore(grant.expiresAt)) {
            activeGrant.compareAndSet(grant, null);
            return null;
        }

        List<Account> accounts = userDao.queryAccountByUid(grant.uid);
        if (accounts.size() != 1 || accounts.get(0).getBan() == 1L
                || accounts.get(0).getSecret() == null || accounts.get(0).getSecret().isBlank()) {
            activeGrant.compareAndSet(grant, null);
            return null;
        }
        return new LocalAccountCredential(grant.uid, accounts.get(0).getSecret());
    }

    public boolean isBilibiliWindowsRequest(JSONObject body) {
        return body != null
                && "2".equals(body.get("channelId"))
                && "2".equals(body.get("subChannel"))
                && body.get("platform") instanceof Integer platform && platform == 2
                && body.get("extension") instanceof String;
    }

    public record LocalAccountCredential(long uid, String secret) {}

    private record Grant(long uid, Instant expiresAt) {}
}
