package app.nlg.core.engine

/**
 * The Vulkan device of a [Developer] is lost (driver reset or a GPU job that did not finish in time). Permanent: every
 * later call on this developer and its [DarkroomSession]s fails the same way. Close the developer and create a new one.
 */
class DeviceLostException(message: String) : IllegalStateException(message) {
    companion object {
        /** Start of the engine's error message for NLG_ERROR_DEVICE_LOST (include/nlg/nlg.h). */
        internal const val PREFIX = "device lost: "
    }
}
