package com.wms.marketplace.admins;

import java.util.Set;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.WebUtils;

import com.wms.marketplace.web.ApiException;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Everything under /api needs an administrator signed in, except signing in, first setup and the health check. */
@Configuration
public class AccessConfig implements WebMvcConfigurer {

    private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");

    private final Admins admins;

    AccessConfig(Admins admins) {
        this.admins = admins;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SameSite()).addPathPatterns("/api/**");
        registry.addInterceptor(new SignedInOnly()).addPathPatterns("/api/**").excludePathPatterns("/api/session", "/api/setup", "/api/health");
    }

    /** Browsers say when another site made them send a request; nothing is changed for those. */
    private static final class SameSite implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            String from = request.getHeader("Sec-Fetch-Site");
            if (!READING.contains(request.getMethod()) && from != null && !from.equals("same-origin") && !from.equals("none")) {
                throw new ApiException(HttpStatus.FORBIDDEN, "This request came from another site");
            }
            return true;
        }
    }

    private final class SignedInOnly implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            Cookie cookie = WebUtils.getCookie(request, SessionController.COOKIE);
            SignedIn who = admins.find(cookie == null ? null : cookie.getValue())
                    .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Sign in to continue"));
            request.setAttribute(SignedIn.ATTRIBUTE, who);
            return true;
        }
    }
}
