package com.reposteria.backend.security;

import com.reposteria.backend.api.ApiErrorFactory;
import com.reposteria.backend.api.ApiErrorResponse;
import com.reposteria.backend.identity.SessionAuthenticationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;

import com.reposteria.backend.identity.IdentityCrypto;
import com.reposteria.backend.security.CsrfTokenMaterializingFilter;

@Configuration
public class SecurityConfiguration {

    @Bean
    SessionAuthenticationFilter sessionAuthenticationFilter(JdbcClient jdbc, IdentityCrypto crypto) {
        return new SessionAuthenticationFilter(jdbc, crypto);
    }

    @Bean
    UserDetailsService disableFrameworkPasswordAuthentication() {
        return username -> {
            throw new UsernameNotFoundException("Password authentication is available only through the identity API");
        };
    }

    @Bean
    SecurityFilterChain apiSecurity(
            HttpSecurity http,
            ApiErrorFactory errorFactory,
            ObjectMapper objectMapper,
            SessionAuthenticationFilter sessionAuthenticationFilter) throws Exception {
        AuthenticationEntryPoint authenticationEntryPoint = (request, response, exception) ->
                writeError(request, response, errorFactory, objectMapper, HttpStatus.UNAUTHORIZED,
                        "UNAUTHENTICATED", "Authentication is required");
        AccessDeniedHandler accessDeniedHandler = (request, response, exception) ->
                writeError(request, response, errorFactory, objectMapper, HttpStatus.FORBIDDEN,
                        "FORBIDDEN", "Access is forbidden");

        http
                .csrf(csrf -> csrf.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(
                                "/api/v1/auth/register",
                                "/api/v1/auth/dni/lookup",
                                "/api/v1/auth/login",
                                "/api/v1/auth/verify-email",
                                "/api/v1/auth/verify-email/resend",
                                "/api/v1/auth/password/forgot",
                                "/api/v1/auth/password/reset",
                                "/api/v1/auth/2fa/challenge").permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterAfter(new CsrfTokenMaterializingFilter(), CsrfFilter.class);
        http.addFilterBefore(sessionAuthenticationFilter, AnonymousAuthenticationFilter.class);
        return http.build();
    }

    private void writeError(
            HttpServletRequest request,
            HttpServletResponse response,
            ApiErrorFactory errorFactory,
            ObjectMapper objectMapper,
            HttpStatus status,
            String code,
            String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/json");
        ApiErrorResponse error = errorFactory.create(request, status, code, message, List.of());
        objectMapper.writeValue(response.getOutputStream(), error);
    }
}
