package org.carebridge.api.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.HashSet;
import java.util.Optional;
import org.carebridge.api.identity.Account;
import org.carebridge.api.identity.IdentityStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Re-reads the signed-in account on every request, before any role check runs.
 *
 * <p>The session keeps the role authority granted at sign-in, and URL rules such as
 * {@code /api/v1/admin/**} only look at that authority. Without this filter a deactivated
 * administrator, or an account moved to another role, kept the old role's routes until the
 * session expired. Now:
 *
 * <ul>
 *   <li>account gone, deactivated, without a password, or given another role → the session is
 *       invalidated and the request continues signed out (protected routes answer 401);</li>
 *   <li>same role but other permissions (role matrix changed) → the session's authorities are
 *       replaced with the current ones.</li>
 * </ul>
 *
 * Only account ids are logged.
 */
public class SessionAccountFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(SessionAccountFilter.class);

    private final IdentityStore identities;
    private final SecurityContextHolderStrategy contextHolder;
    private final SecurityContextRepository contextRepository;

    public SessionAccountFilter(IdentityStore identities, SecurityContextHolderStrategy contextHolder,
            SecurityContextRepository contextRepository) {
        this.identities = identities;
        this.contextHolder = contextHolder;
        this.contextRepository = contextRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = contextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof CareBridgeUser user) {
            Optional<Account> current = identities.findById(user.id());
            if (current.isEmpty() || !current.get().canSignIn() || current.get().role() != user.role()) {
                endSession(request, user);
            } else {
                refreshAuthorities(request, response, user, current.get());
            }
        }
        chain.doFilter(request, response);
    }

    private void endSession(HttpServletRequest request, CareBridgeUser user) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        contextHolder.clearContext();
        log.info("session ended: account {} is no longer active in its signed-in role", user.id());
    }

    private void refreshAuthorities(HttpServletRequest request, HttpServletResponse response, CareBridgeUser user,
            Account account) {
        CareBridgeUser fresh = new CareBridgeUser(account);
        fresh.eraseCredentials();
        if (new HashSet<>(fresh.getAuthorities()).equals(new HashSet<>(user.getAuthorities()))) {
            return;
        }
        SecurityContext context = contextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(fresh, null,
                fresh.getAuthorities()));
        contextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        log.info("session permissions refreshed for account {}", user.id());
    }
}
