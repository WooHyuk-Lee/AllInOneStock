package com.lee.AllInOneStocks.global.security;

import com.lee.AllInOneStocks.domain.user.User;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class AccountOwnership {
    private AccountOwnership() {}

    public static void requireOwner(User owner) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (owner == null || authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || !authentication.getName().equals(owner.getEmail())) {
            throw new AccessDeniedException("본인 계좌에만 접근할 수 있습니다.");
        }
    }
}
