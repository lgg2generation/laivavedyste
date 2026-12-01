package lt.ekdev.learnunlock.domain.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

const val CARD_TYPE_MULTIPLE_CHOICE = "multiple_choice"

/**
 * The options of a valid multiple-choice card, in stored order: [type] is
 * `multiple_choice` and [optionsJson] is a JSON array of at least two distinct strings
 * that contains [answer]. Null otherwise; such a card is shown as a recall card. The one
 * check used for both ordering and display (FR-18).
 */
fun choiceOptions(type: String, optionsJson: String?, answer: String?): List<String>? {
    if (type != CARD_TYPE_MULTIPLE_CHOICE || optionsJson == null || answer == null) return null
    val array = try {
        Json.parseToJsonElement(optionsJson) as? JsonArray
    } catch (e: IllegalArgumentException) { // SerializationException is one
        null
    } ?: return null
    val options = array.map { element ->
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        primitive.content
    }
    if (options.size < 2 || options.toSet().size != options.size || answer !in options) return null
    return options
}
