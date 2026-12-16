package org.carebridge.api.security;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.carebridge.api.identity.IdentityStore;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Loads accounts by handle. Inactive accounts and accounts without a password are disabled.
 *
 * <p>Spring Security compares the password before it looks at the account's status, so an account
 * without a password is given a hash of a random value made at startup: the comparison costs the
 * same as for any account, never matches, and the attempt fails like every other wrong sign-in.
 */
@Service
public class AccountUserDetailsService implements UserDetailsService {

    private final IdentityStore identities;
    private final String unusablePasswordHash;

    public AccountUserDetailsService(IdentityStore identities, PasswordEncoder passwordEncoder) {
        this.identities = identities;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.unusablePasswordHash = passwordEncoder.encode(HexFormat.of().formatHex(secret));
    }

    @Override
    public UserDetails loadUserByUsername(String handle) {
        return identities.findByHandle(handle)
                .map(account -> new CareBridgeUser(account, unusablePasswordHash))
                .orElseThrow(() -> new UsernameNotFoundException("unknown account"));
    }
}
