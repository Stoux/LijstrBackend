package nl.lijstr.importer

import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile

/** Every bean in this module carries `@Profile(IMPORT_PROFILE)`; `ImporterProfileTest` enforces it. */
@Configuration(proxyBeanMethods = false)
@Profile(IMPORT_PROFILE)
class ImporterConfiguration

const val IMPORT_PROFILE = "import"
