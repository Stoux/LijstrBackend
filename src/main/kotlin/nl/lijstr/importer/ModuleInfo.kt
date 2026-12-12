package nl.lijstr.importer

import org.springframework.modulith.ApplicationModule
import org.springframework.modulith.PackageInfo

/** One-off import of the legacy data. Only active under the `import` profile, deleted after cutover. */
@PackageInfo
@ApplicationModule(displayName = "Importer")
class ModuleInfo
