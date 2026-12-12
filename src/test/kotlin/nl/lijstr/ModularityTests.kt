package nl.lijstr

import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules
import org.springframework.modulith.docs.Documenter
import kotlin.test.assertEquals

class ModularityTests {
    private val modules = ApplicationModules.of(LijstrApplication::class.java)

    @Test
    fun `modules respect their boundaries`() {
        modules.verify()
    }

    @Test
    fun `all feature modules plus platform exist`() {
        assertEquals(
            setOf(
                "admin",
                "catalog",
                "groups",
                "identity",
                "importer",
                "integrations",
                "lists",
                "movienight",
                "opinions",
                "platform",
                "social",
                "stats",
                "watching",
            ),
            modules.map { it.identifier.toString() }.toSet(),
        )
    }

    @Test
    fun `writes module docs`() {
        // Lands in build/spring-modulith-docs.
        Documenter(modules)
            .writeModulesAsPlantUml()
            .writeIndividualModulesAsPlantUml()
            .writeModuleCanvases()
    }
}
