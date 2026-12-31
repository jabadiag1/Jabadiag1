package com.jabadiag.app

/**
 * Catálogo base de vehículos y capacidades.
 *
 * Una capacidad solo debe marcarse como SUPPORTED cuando exista un procedimiento
 * implementado y validado para la combinación vehículo/ECU/interfaz.
 */
enum class SupportLevel {
    SUPPORTED,
    REQUIRES_PRO_INTERFACE,
    NOT_SUPPORTED,
    UNKNOWN
}

enum class ServiceFunction {
    INJECTOR_CODING,
    DPF_REGENERATION,
    BATTERY_REGISTRATION,
    EPB_SERVICE,
    ABS_BLEEDING,
    OIL_RESET,
    STEERING_ANGLE_CALIBRATION,
    TRANSMISSION_ADAPTATION,
    ACTUATOR_TEST,
    ECU_CODING
}

data class VehicleIdentity(
    val make: String? = null,
    val model: String? = null,
    val modelYear: Int? = null,
    val engineCode: String? = null,
    val vin: String? = null
)

data class EcuDescriptor(
    val name: String,
    val system: String,
    val protocol: String,
    val address: String? = null
)

data class ServiceCapability(
    val function: ServiceFunction,
    val support: SupportLevel,
    val requiredInterface: String,
    val notes: String
)

data class VehicleProfile(
    val identity: VehicleIdentity,
    val ecus: List<EcuDescriptor> = emptyList(),
    val capabilities: List<ServiceCapability> = emptyList()
)

/**
 * Registro inicial vacío de compatibilidades verificadas.
 * No se atribuye compatibilidad a una marca/modelo hasta disponer de datos
 * específicos y pruebas reales.
 */
object VehicleCatalog {
    private val profiles = mutableListOf<VehicleProfile>()

    @Synchronized
    fun addVerifiedProfile(profile: VehicleProfile) {
        val vin = profile.identity.vin?.takeIf { it.isNotBlank() }
        profiles.removeAll {
            vin != null && it.identity.vin.equals(vin, ignoreCase = true)
        }
        profiles.add(profile)
    }

    @Synchronized
    fun findByVin(vin: String): VehicleProfile? =
        profiles.firstOrNull { it.identity.vin.equals(vin, ignoreCase = true) }

    @Synchronized
    fun find(make: String, model: String, year: Int? = null): List<VehicleProfile> =
        profiles.filter {
            it.identity.make.equals(make, ignoreCase = true) &&
                it.identity.model.equals(model, ignoreCase = true) &&
                (year == null || it.identity.modelYear == year)
        }

    fun capability(profile: VehicleProfile, function: ServiceFunction): ServiceCapability =
        profile.capabilities.firstOrNull { it.function == function }
            ?: ServiceCapability(
                function = function,
                support = SupportLevel.UNKNOWN,
                requiredInterface = "Por determinar",
                notes = "Compatibilidad pendiente de identificar y validar para esta ECU."
            )
}
