package io.pocketosc.extensions

data class ExtensionServiceDescriptor(
    val packageName: String,
    val serviceClass: String,
    val apiVersion: Int = EXTENSION_API_VERSION,
    val extensionId: String = packageName,
) {
    init {
        require(packageName.isNotBlank())
        require(serviceClass.isNotBlank())
        require(apiVersion > 0)
        require(extensionId.isNotBlank())
    }
}
