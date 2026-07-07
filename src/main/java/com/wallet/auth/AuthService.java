package com.wallet.auth;

import com.wallet.auth.dto.AuthDtos.*;
import com.wallet.auth.jwt.JwtService;
import com.wallet.common.exception.BusinessException;
import com.wallet.common.exception.ErrorCode;
import com.wallet.notification.EmailService;
import com.wallet.user.Role;
import com.wallet.user.RoleRepository;
import com.wallet.user.User;
import com.wallet.user.UserRepository;
import com.wallet.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final VerificationTokenRepository verificationTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginAttemptService loginAttemptService;
    private final EmailService emailService;
    private final WalletService walletService;

    @Value("${app.jwt.refresh-token-ttl-seconds}")
    private long refreshTtlSeconds;

    // ------------------------------------------------------------------ signup

    @Transactional
    public void signup(SignupRequest request) {
        if (userRepository.existsByEmail(request.email())) {
            throw new BusinessException(ErrorCode.EMAIL_ALREADY_REGISTERED, "Email already registered");
        }
        Role userRole = roleRepository.findByName(Role.USER).orElseThrow();
        User user = userRepository.save(User.builder()
                .email(request.email().toLowerCase())
                .passwordHash(passwordEncoder.encode(request.password()))
                .fullName(request.fullName())
                .enabled(true)
                .emailVerified(false)
                .roles(Set.of(userRole))
                .build());

        walletService.createWalletFor(user);   // every user gets a default wallet

        String token = issueVerificationToken(user, VerificationToken.Type.EMAIL_VERIFICATION,
                Duration.ofHours(24));
        emailService.send(user.getEmail(), "Verify your email",
                "Verification token: " + token);
    }

    @Transactional
    public void verifyEmail(String token) {
        VerificationToken vt = consumeToken(token, VerificationToken.Type.EMAIL_VERIFICATION);
        vt.getUser().setEmailVerified(true);
    }

    // ------------------------------------------------------------------ login

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String email = request.email().toLowerCase();
        if (loginAttemptService.isBlocked(email)) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED,
                    "Too many failed attempts. Try again later.");
        }
        User user = userRepository.findByEmail(email).orElse(null);
        // Same error for "no user" and "bad password" — do not leak which emails exist.
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            loginAttemptService.recordFailure(email);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, "Invalid email or password");
        }
        if (!user.isEmailVerified()) {
            throw new BusinessException(ErrorCode.EMAIL_NOT_VERIFIED, "Please verify your email first");
        }
        loginAttemptService.reset(email);
        return issueTokenPair(user);
    }

    // ------------------------------------------------------------------ refresh (rotation)

    /**
     * Refresh-token ROTATION: each refresh revokes the old token and issues a
     * new one. If a stolen token is replayed after rotation, the hash lookup
     * finds a revoked token → we revoke the whole family (defence against
     * token theft, per OAuth2 BCP).
     */
    @Transactional
    public AuthResponse refresh(String rawRefreshToken) {
        RefreshToken stored = refreshTokenRepository
                .findByTokenHash(TokenHasher.sha256(rawRefreshToken))
                .orElseThrow(() -> new BusinessException(ErrorCode.TOKEN_INVALID, "Unknown refresh token"));

        if (stored.isRevoked()) {
            // Reuse detected → assume compromise, kill every session for this user.
            refreshTokenRepository.revokeAllForUser(stored.getUser().getId());
            throw new BusinessException(ErrorCode.TOKEN_INVALID, "Token reuse detected; all sessions revoked");
        }
        if (!stored.isValid()) {
            throw new BusinessException(ErrorCode.TOKEN_EXPIRED, "Refresh token expired");
        }
        stored.setRevoked(true);
        return issueTokenPair(stored.getUser());
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        refreshTokenRepository.findByTokenHash(TokenHasher.sha256(rawRefreshToken))
                .ifPresent(rt -> rt.setRevoked(true));
        // Access token stays valid until its 15-min expiry — acceptable window,
        // and the reason access tokens are short-lived.
    }

    // ------------------------------------------------------------------ password reset

    @Transactional
    public void forgotPassword(String email) {
        // Always respond 200 upstream — never reveal whether the email exists.
        userRepository.findByEmail(email.toLowerCase()).ifPresent(user -> {
            String token = issueVerificationToken(user, VerificationToken.Type.PASSWORD_RESET,
                    Duration.ofMinutes(30));
            emailService.send(user.getEmail(), "Password reset",
                    "Reset token: " + token);
        });
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        VerificationToken vt = consumeToken(request.token(), VerificationToken.Type.PASSWORD_RESET);
        User user = vt.getUser();
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        // Password changed → every existing session is suspect.
        refreshTokenRepository.revokeAllForUser(user.getId());
    }

    // ------------------------------------------------------------------ helpers

    private AuthResponse issueTokenPair(User user) {
        String access = jwtService.generateAccessToken(user);
        String rawRefresh = TokenHasher.newToken();
        refreshTokenRepository.save(RefreshToken.builder()
                .user(user)
                .tokenHash(TokenHasher.sha256(rawRefresh))
                .expiresAt(Instant.now().plusSeconds(refreshTtlSeconds))
                .revoked(false)
                .build());
        return AuthResponse.bearer(access, rawRefresh, jwtService.getAccessTokenTtlSeconds());
    }

    private String issueVerificationToken(User user, VerificationToken.Type type, Duration ttl) {
        String raw = TokenHasher.newToken();
        verificationTokenRepository.save(VerificationToken.builder()
                .user(user)
                .tokenHash(TokenHasher.sha256(raw))
                .type(type)
                .expiresAt(Instant.now().plus(ttl))
                .used(false)
                .build());
        return raw;
    }

    private VerificationToken consumeToken(String raw, VerificationToken.Type type) {
        VerificationToken vt = verificationTokenRepository
                .findByTokenHashAndType(TokenHasher.sha256(raw), type)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOKEN_INVALID, "Invalid token"));
        if (!vt.isValid()) {
            throw new BusinessException(ErrorCode.TOKEN_EXPIRED, "Token expired or already used");
        }
        vt.setUsed(true);
        return vt;
    }

    /** Placeholder for a UUID reference used by controllers if needed. */
    public UUID currentUserId(String principalName) {
        return UUID.fromString(principalName);
    }
}
