package nl.lijstr.platform

import org.springframework.modulith.ApplicationModule
import org.springframework.modulith.PackageInfo

/** Cross-cutting infrastructure every module may use: web, errors, security, generated jOOQ code. */
@PackageInfo
@ApplicationModule(displayName = "Platform", type = ApplicationModule.Type.OPEN)
class ModuleInfo
