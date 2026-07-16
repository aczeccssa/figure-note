package com.lestere.figurenote.contract.common

import kotlinx.serialization.json.Json

val ContractJson: Json = Json {
    classDiscriminator = "type"
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = false
}
