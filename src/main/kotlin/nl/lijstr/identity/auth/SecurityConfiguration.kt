package nl.lijstr.identity.auth

import jakarta.servlet.DispatcherType
import nl.lijstr.identity.CurrentUsers
import nl.lijstr.identity.account.UserRepository
import nl.lijstr.identity.passkey.PasskeyLoginHandler
import nl.lijstr.identity.passkey.PasskeyUserEntities
import nl.lijstr.identity.passkey.Passkeys
import nl.lijstr.platform.LijstrProperties
import nl.lijstr.platform.security.ProblemResponseWriter
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.ProviderManager
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.security.web.csrf.CsrfTokenRepository
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity
import org.springframework.security.web.webauthn.authentication.PublicKeyCredentialRequestOptionsFilter
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationProvider
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations
import org.springframework.security.web.webauthn.registration.PublicKeyCredentialCreationOptionsFilter
import org.springframework.security.web.webauthn.registration.WebAuthnRegistrationFilter
import org.springframework.session.web.http.CookieSerializer
import org.springframework.session.web.http.DefaultCookieSerializer
import java.time.Clock

/**
 * Deny by default; every public route is listed here. Admin routes only need a login at this
 * level, the `admin` permission is checked in code. Session cookie `LIJSTR_SESSION`, CSRF via the
 * SPA cookie pair `XSRF-TOKEN` / `X-XSRF-TOKEN`.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        problemResponseWriter: ProblemResponseWriter,
        contextRepository: SecurityContextRepository,
        csrfTokenRepository: CsrfTokenRepository,
        currentUsers: CurrentUsers,
        users: UserRepository,
        clock: Clock,
        relyingParty: WebAuthnRelyingPartyOperations,
        passkeys: Passkeys,
        userDetailsService: UserDetailsService,
        passkeyLoginHandler: PasskeyLoginHandler,
        sessionCookies: CookieSerializer,
    ): SecurityFilterChain {
        // Not in the Kotlin DSL yet: SPA token handling, with our repository so logins can rotate it.
        http.csrf {
            it.spa()
            it.csrfTokenRepository(csrfTokenRepository)
            // Media servers post here with the token in the URL as their only credential.
            it.ignoringRequestMatchers(PathPatternRequestMatcher.pathPattern(HttpMethod.POST, WEBHOOKS))
        }
        http {
            authorizeHttpRequests {
                authorize(EndpointRequest.to("health", "info"), permitAll)
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ERROR), permitAll)
                PUBLIC_ROUTES.forEach { (method, path) ->
                    authorize(PathPatternRequestMatcher.pathPattern(method, path), permitAll)
                }
                authorize("/api/v1/**", authenticated)
                authorize(anyRequest, denyAll)
            }
            securityContext {
                securityContextRepository = contextRepository
            }
            exceptionHandling {
                authenticationEntryPoint = problemResponseWriter
                accessDeniedHandler = problemResponseWriter
            }
            httpBasic { disable() }
            formLogin { disable() }
            logout { disable() }
            requestCache { requestCache = NullRequestCache() }
            addFilterBefore<AuthorizationFilter>(ActiveUserFilter(currentUsers, users, clock))
            addFilterBefore<AuthorizationFilter>(RememberMeRenewal(sessionCookies, clock))
        }
        passkeyFilters(relyingParty, passkeys, userDetailsService, passkeyLoginHandler, contextRepository).forEach {
            http.addFilterAfter(it, AuthorizationFilter::class.java)
        }
        return http.build()
    }

    // Spring's WebAuthn configurer has fixed URLs; built by hand to live under /api/v1/auth/webauthn.
    private fun passkeyFilters(
        relyingParty: WebAuthnRelyingPartyOperations,
        passkeys: Passkeys,
        userDetailsService: UserDetailsService,
        handler: PasskeyLoginHandler,
        contextRepository: SecurityContextRepository,
    ) = listOf(
        PublicKeyCredentialCreationOptionsFilter(relyingParty).apply {
            setRequestMatcher(post("$WEBAUTHN/register/options"))
        },
        WebAuthnRegistrationFilter(passkeys, relyingParty).apply {
            setRegisterCredentialMatcher(post("$WEBAUTHN/register"))
            // Removing goes through DELETE /me/passkeys/{id}.
            setRemoveCredentialMatcher { false }
        },
        PublicKeyCredentialRequestOptionsFilter(relyingParty).apply {
            setRequestMatcher(post("$WEBAUTHN/authenticate/options"))
        },
        WebAuthnAuthenticationFilter().apply {
            setRequiresAuthenticationRequestMatcher(post("$WEBAUTHN/login"))
            setAuthenticationManager(ProviderManager(WebAuthnAuthenticationProvider(relyingParty, userDetailsService)))
            setSecurityContextRepository(contextRepository)
            setSessionAuthenticationStrategy(ChangeSessionIdAuthenticationStrategy())
            setAuthenticationSuccessHandler(handler)
            setAuthenticationFailureHandler(handler)
        },
    )

    @Bean
    fun relyingParty(
        properties: LijstrProperties,
        userEntities: PasskeyUserEntities,
        passkeys: Passkeys,
    ): WebAuthnRelyingPartyOperations {
        val url = properties.publicUrl
        val origin = "${url.scheme}://${url.authority}"
        val rp =
            PublicKeyCredentialRpEntity
                .builder()
                .id(url.host)
                .name("Lijstr")
                .build()
        return Webauthn4JRelyingPartyOperations(userEntities, passkeys, rp, setOf(origin))
    }

    @Bean
    fun securityContextRepository(): SecurityContextRepository = HttpSessionSecurityContextRepository()

    /** Secure unless the app runs on plain http (local docker), where the browser would drop it. */
    @Bean
    fun csrfTokenRepository(properties: LijstrProperties): CsrfTokenRepository =
        CookieCsrfTokenRepository.withHttpOnlyFalse().apply {
            setCookieCustomizer { it.sameSite("Lax").secure(properties.publicUrl.scheme != "http") }
        }

    @Bean
    fun passwordEncoder(): PasswordEncoder = BCryptPasswordEncoder()

    @Bean
    fun sessionCookieSerializer(): CookieSerializer =
        RememberMeCookies().apply {
            setCookieName("LIJSTR_SESSION")
            setUseHttpOnlyCookie(true)
            setUseSecureCookie(true)
            setSameSite("Lax")
            setCookiePath("/")
        }

    /**
     * Spring's own remember-me makes the cookie live forever; this one lives as long as the
     * remember-me session can (90 days, renewed by [RememberMeRenewal]).
     */
    private class RememberMeCookies : DefaultCookieSerializer() {
        override fun writeCookieValue(cookieValue: CookieSerializer.CookieValue) {
            if (cookieValue.request.getAttribute(SessionLogin.REMEMBER_ME_ATTRIBUTE) != null) {
                cookieValue.cookieMaxAge = SessionLogin.REMEMBER_ME.seconds.toInt()
            }
            super.writeCookieValue(cookieValue)
        }
    }

    companion object {
        const val WEBAUTHN = "/api/v1/auth/webauthn"
        const val WEBHOOKS = "/api/v1/webhooks/{token}"

        val PUBLIC_ROUTES =
            listOf(
                HttpMethod.GET to "/api/v1/ping",
                HttpMethod.GET to "/api/v1/openapi.json",
                HttpMethod.GET to "/api/v1/quotes/today",
                HttpMethod.POST to "/api/v1/auth/login",
                // The second step; only works with a password step held in this session.
                HttpMethod.POST to "/api/v1/auth/login/code",
                HttpMethod.POST to "/api/v1/auth/logout",
                HttpMethod.POST to "/api/v1/auth/password-reset",
                HttpMethod.POST to "/api/v1/auth/password-reset/confirm",
                HttpMethod.POST to "/api/v1/auth/email-change/confirm",
                HttpMethod.POST to "$WEBAUTHN/authenticate/options",
                HttpMethod.POST to "$WEBAUTHN/login",
                HttpMethod.GET to "/api/v1/invites/{token}",
                HttpMethod.POST to "/api/v1/invites/{token}/accept",
                // Logged in, or logged out with login + password (reactivates a deactivated account).
                HttpMethod.POST to "/api/v1/invites/{token}/accept-existing",
                HttpMethod.GET to "/api/v1/groups/{slug}",
                HttpMethod.GET to "/api/v1/groups/{slug}/counts",
                HttpMethod.GET to "/api/v1/groups/{slug}/films",
                HttpMethod.GET to "/api/v1/groups/{slug}/stats",
                // With a public group's slug; without one it asks for a login in code.
                HttpMethod.GET to "/api/v1/feed",
                HttpMethod.GET to "/api/v1/feed/summary",
                // Public groups show their titles to everyone; who's in them follows VisibilityService.
                HttpMethod.GET to "/api/v1/titles/{id}",
                HttpMethod.GET to "/api/v1/titles/{id}/timeline",
                HttpMethod.GET to "/api/v1/titles/{id}/comments",
                HttpMethod.GET to "/api/v1/users/{username}/films",
                HttpMethod.GET to "/api/v1/users/{username}/favourites",
                HttpMethod.GET to "/api/v1/users/{username}/shows",
                HttpMethod.GET to "/api/v1/groups/{slug}/shows",
                HttpMethod.GET to "/api/v1/shows/{id}",
                HttpMethod.GET to "/api/v1/shows/{id}/seasons/{n}",
                HttpMethod.GET to "/api/v1/episodes/{id}",
                // The secret token in the URL is the credential (calendar apps can't log in).
                HttpMethod.GET to "/api/v1/ical/{token}.ics",
                HttpMethod.POST to WEBHOOKS,
                // Filmavond guests have no account: the controller lets in members and signed guest tokens only.
                HttpMethod.GET to "/api/v1/movie-nights/{code}",
                HttpMethod.POST to "/api/v1/movie-nights/{code}/guests",
                HttpMethod.POST to "/api/v1/movie-nights/{code}/leave",
                HttpMethod.PUT to "/api/v1/movie-nights/{code}/answers",
                HttpMethod.GET to "/api/v1/movie-nights/{code}/stream",
                HttpMethod.GET to "/api/v1/movie-nights/{code}/deck",
                HttpMethod.PUT to "/api/v1/movie-nights/{code}/votes/{titleId}",
            )

        private fun post(path: String) = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, path)
    }
}
