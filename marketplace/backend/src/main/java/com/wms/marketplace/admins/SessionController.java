package com.wms.marketplace.admins;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.wms.marketplace.web.LocalRequests;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Signing in and out, and making the first administrator. */
@RestController
public class SessionController {

    public static final String COOKIE = "MARKETPLACE_SESSION";

    private final Admins admins;
    private final boolean onThisComputer;

    SessionController(Admins admins, @Value("${marketplace.setup.on-this-computer:true}") boolean onThisComputer) {
        this.admins = admins;
        this.onThisComputer = onThisComputer;
    }

    /**
     * @param signedIn     who is signed in, if anyone
     * @param setupNeeded  there is no administrator yet
     * @param setupKeyNeeded making the first one needs the setup key, from where this request came
     */
    public record Session(SignedIn signedIn, boolean setupNeeded, boolean setupKeyNeeded) {
    }

    public record SignIn(@NotBlank(message = "Enter your user ID") String userId, @NotBlank(message = "Enter your password") String password) {
    }

    public record SetUp(@NotBlank(message = "Choose a user ID") String userId,
                        @NotBlank(message = "Enter your name") @Size(max = 100, message = "is too long") String name,
                        @NotBlank(message = "Choose a password") String password, String setupKey) {
    }

    public record NewPassword(@NotBlank(message = "Enter your password") String current, @NotBlank(message = "Choose a password") String password) {
    }

    @GetMapping("/api/session")
    public Session current(@CookieValue(name = COOKIE, required = false) String token, HttpServletRequest request) {
        boolean setup = admins.setupNeeded();
        return new Session(admins.find(token).orElse(null), setup, setup && !here(request));
    }

    @PostMapping("/api/session")
    public ResponseEntity<Session> signIn(@Valid @RequestBody SignIn body, HttpServletRequest request) {
        String token = admins.signIn(body.userId(), body.password());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(token, Admins.SESSION, request))
                .body(new Session(admins.find(token).orElseThrow(), false, false));
    }

    @DeleteMapping("/api/session")
    public ResponseEntity<Void> signOut(@CookieValue(name = COOKIE, required = false) String token, HttpServletRequest request) {
        admins.signOut(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request)).build();
    }

    @PostMapping("/api/setup")
    public ResponseEntity<Session> setUp(@Valid @RequestBody SetUp body, HttpServletRequest request) {
        admins.setUp(body.userId(), body.name(), body.password(), body.setupKey(), here(request));
        return signIn(new SignIn(body.userId(), body.password()), request);
    }

    @PostMapping("/api/session/password")
    public ResponseEntity<Void> changePassword(@RequestAttribute(SignedIn.ATTRIBUTE) SignedIn who, @Valid @RequestBody NewPassword body) {
        admins.changePassword(who, body.current(), body.password());
        return ResponseEntity.noContent().build();
    }

    private boolean here(HttpServletRequest request) {
        return onThisComputer && LocalRequests.isLocal(request);
    }

    private static String cookie(String value, Duration maxAge, HttpServletRequest request) {
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(request.isSecure()).sameSite("Strict").path("/api")
                .maxAge(maxAge).build().toString();
    }
}
