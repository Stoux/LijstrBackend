package nl.lijstr.platform.web

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.Paths
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.servers.Server
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.boot.info.BuildProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {
    @Bean
    fun openApi(buildProperties: BuildProperties): OpenAPI =
        OpenAPI()
            .info(Info().title("Lijstr API").version(buildProperties.version))
            // Relative, so generated clients call the origin they were served from.
            .servers(listOf(Server().url("")))

    // Generated clients can't fill in {version}, so the spec documents the current version's concrete paths.
    @Bean
    fun apiVersionPathCustomizer(): OpenApiCustomizer =
        OpenApiCustomizer { openApi ->
            val paths = Paths()
            openApi.paths.orEmpty().forEach { (path, item) ->
                paths.addPathItem(path.replace("{version}", CURRENT_API_VERSION), item)
            }
            openApi.paths = paths
        }

    companion object {
        const val CURRENT_API_VERSION = "v1"
    }
}
