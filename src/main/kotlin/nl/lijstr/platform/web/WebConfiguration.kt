package nl.lijstr.platform.web

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Clock

@Configuration(proxyBeanMethods = false)
class WebConfiguration : WebMvcConfigurer {
    // Every Lijstr controller lives under /api/{version}; Spring's API versioning resolves and
    // validates the segment (spring.mvc.apiversion.* in application.yaml).
    override fun configurePathMatch(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix("/api/{version}", HandlerTypePredicate.forBasePackage("nl.lijstr"))
    }

    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
