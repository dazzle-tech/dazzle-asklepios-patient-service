package com.dazzle.asklepios.integration.waseel.service;

import com.dazzle.asklepios.domain.User;
import com.dazzle.asklepios.repository.UserRepository;
import com.dazzle.asklepios.security.SecurityUtils;
import com.dazzle.asklepios.web.rest.errors.BadRequestAlertException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** The "Can Settle Claim Account" user access, needed to settle a claim account and to send it to ZATCA. */
@Component
@RequiredArgsConstructor
public class ClaimAccountPermission {

    private static final String ENTITY_NAME = "claimAccountSettlement";

    private final UserRepository userRepository;

    public static final String PERMISSION_DENIED = "You do not have permission to settle claim accounts.";

    /** @return the login of the current user, who holds the access */
    public String requireCanSettle() {
        String login = SecurityUtils.getCurrentUserLogin()
                .orElseThrow(() -> new BadRequestAlertException(
                        "Current user is not authenticated.",
                        ENTITY_NAME,
                        "user.notAuthenticated"
                ));
        if (!canSettle(login)) {
            throw new BadRequestAlertException(PERMISSION_DENIED, ENTITY_NAME, "permissionDenied");
        }
        return login;
    }

    /** Whether the current user holds the access, without failing. */
    public boolean currentUserCanSettle() {
        return SecurityUtils.getCurrentUserLogin().map(this::canSettle).orElse(false);
    }

    private boolean canSettle(String login) {
        return userRepository.findByLogin(login)
                .map(User::isCanSettleClaimAccount)
                .orElse(false);
    }
}
