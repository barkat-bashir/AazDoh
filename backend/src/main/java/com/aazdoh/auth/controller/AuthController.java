package com.aazdoh.auth.controller;

import com.aazdoh.auth.dto.AuthResponse;
import com.aazdoh.auth.dto.ForgotPasswordRequest;
import com.aazdoh.auth.dto.LoginRequest;
import com.aazdoh.auth.dto.RefreshTokenRequest;
import com.aazdoh.auth.dto.RegisterRequest;
import com.aazdoh.auth.dto.ResetPasswordRequest;
import com.aazdoh.auth.service.AuthService;
import com.aazdoh.auth.service.JwtService;
import com.aazdoh.common.exception.UnauthorizedException;
import com.aazdoh.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Endpoints for user registration, authentication, and token refreshing")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;

    @Value("${aazdoh.cookie.secure:false}")
    private boolean cookieSecure;

    @Value("${aazdoh.cookie.same-site:}")
    private String cookieSameSite;

    @Value("${aazdoh.app.frontend-url:http://localhost:5173}")
    private String frontendUrl;

    public AuthController(AuthService authService, JwtService jwtService) {
        this.authService = authService;
        this.jwtService = jwtService;
    }

    private ResponseCookie buildRefreshTokenCookie(String value, long maxAgeSeconds) {
        boolean isSecure = cookieSecure || (frontendUrl != null && frontendUrl.startsWith("https://"));
        String sameSite = (cookieSameSite != null && !cookieSameSite.isBlank())
                ? cookieSameSite
                : (isSecure ? "None" : "Lax");

        return ResponseCookie.from("refreshToken", value)
                .httpOnly(true)
                .secure(isSecure)
                .sameSite(sameSite)
                .path("/api/v1/auth")
                .maxAge(maxAgeSeconds)
                .build();
    }

    private ResponseCookie createRefreshTokenCookie(String refreshToken, long maxAgeSeconds) {
        return buildRefreshTokenCookie(refreshToken, maxAgeSeconds);
    }

    private ResponseCookie deleteRefreshTokenCookie() {
        return buildRefreshTokenCookie("", 0);
    }

    @PostMapping("/register")
    @Operation(summary = "Register a new user account")
    public ResponseEntity<ApiResponse<AuthResponse>> register(@Valid @RequestBody RegisterRequest request) {
        AuthResponse response = authService.register(request);
        long cookieDurationSeconds = jwtService.getRefreshTokenExpirationMs() / 1000;
        ResponseCookie cookie = createRefreshTokenCookie(response.getRefreshToken(), cookieDurationSeconds);
        return ResponseEntity.status(HttpStatus.CREATED)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.created("Account registered successfully", response));
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate user and issue JWT tokens")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse response = authService.login(request);
        long cookieDurationSeconds = jwtService.getRefreshTokenExpirationMs() / 1000;
        ResponseCookie cookie = createRefreshTokenCookie(response.getRefreshToken(), cookieDurationSeconds);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok("Login successful", response));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh access token using refresh token cookie or request body")
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(
            @CookieValue(name = "refreshToken", required = false) String cookieRefreshToken,
            @RequestBody(required = false) RefreshTokenRequest bodyRequest
    ) {
        String token = (cookieRefreshToken != null && !cookieRefreshToken.isBlank())
                ? cookieRefreshToken
                : (bodyRequest != null ? bodyRequest.getRefreshToken() : null);

        if (token == null || token.isBlank()) {
            throw new UnauthorizedException("Missing refresh token");
        }

        AuthResponse response = authService.refreshToken(new RefreshTokenRequest(token));
        long cookieDurationSeconds = jwtService.getRefreshTokenExpirationMs() / 1000;
        ResponseCookie cookie = createRefreshTokenCookie(response.getRefreshToken(), cookieDurationSeconds);

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok("Token refreshed successfully", response));
    }

    @PostMapping("/logout")
    @Operation(summary = "Logout user and invalidate refresh token cookie")
    public ResponseEntity<ApiResponse<Void>> logout() {
        ResponseCookie clearCookie = deleteRefreshTokenCookie();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, clearCookie.toString())
                .body(ApiResponse.ok("Logout successful", null));
    }

    @PostMapping("/forgot-password")
    @Operation(summary = "Initiate password reset via email link")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        authService.initiatePasswordReset(request);
        return ResponseEntity.ok(ApiResponse.ok("If an account exists with this email, a password reset link has been sent.", null));
    }

    @PostMapping("/reset-password")
    @Operation(summary = "Reset password using reset token")
    public ResponseEntity<ApiResponse<Void>> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.completePasswordReset(request);
        return ResponseEntity.ok(ApiResponse.ok("Password has been reset successfully. You may now sign in.", null));
    }
}
