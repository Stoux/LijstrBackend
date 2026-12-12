package nl.lijstr.platform.security

import jakarta.servlet.DispatcherType
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher

/**
 * Deny by default; every public route is listed here. Session cookie names live in
 * application.yaml (`LIJSTR_SESSION`), CSRF uses the SPA cookie pair `XSRF-TOKEN` / `X-XSRF-TOKEN`.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        problemResponseWriter: ProblemResponseWriter,
    ): SecurityFilterChain {
        // Not in the Kotlin DSL yet.
        http.csrf { it.spa() }
        http {
            authorizeHttpRequests {
                authorize(EndpointRequest.to("health", "info"), permitAll)
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ERROR), permitAll)
                authorize("/api/v1/ping", permitAll)
                authorize("/api/v1/openapi.json", permitAll)
                authorize(anyRequest, denyAll)
            }
            exceptionHandling {
                authenticationEntryPoint = problemResponseWriter
                accessDeniedHandler = problemResponseWriter
            }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            requestCache { requestCache = NullRequestCache() }
        }
        return http.build()
    }
}
