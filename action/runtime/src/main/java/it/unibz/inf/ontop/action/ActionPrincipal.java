package it.unibz.inf.ontop.action;

import java.util.Objects;
import java.util.Set;

/** Identity supplied by the calling application's trusted authentication layer. */
public final class ActionPrincipal {
    private final String tenantId;
    private final String actorId;
    private final Set<String> roles;

    public ActionPrincipal(String tenantId, String actorId, Set<String> roles) {
        this.tenantId = Objects.requireNonNull(tenantId);
        this.actorId = Objects.requireNonNull(actorId);
        this.roles = Set.copyOf(roles);
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getActorId() {
        return actorId;
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    public Set<String> getRoles() {
        return roles;
    }
}
