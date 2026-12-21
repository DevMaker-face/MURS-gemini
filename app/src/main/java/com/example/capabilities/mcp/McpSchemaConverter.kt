package com.example.capabilities.mcp

import com.google.firebase.ai.type.Schema
import org.json.JSONObject

/**
 * Traduce el JSON Schema crudo de una tool MCP al [Schema] de Firebase AI Logic,
 * para que las herramientas remotas aparezcan en las declaraciones de función de
 * Gemini. Los tipos soportados son los del SDK: OBJECT, STRING, INTEGER, NUMBER,
 * BOOLEAN y ARRAY (los enums se describen en el texto para no atarse a helpers).
 */
object McpSchemaConverter {

    /** Propiedades de entrada (`parameters` de FunctionDeclaration). */
    fun properties(inputSchemaJson: String): Map<String, Schema> {
        val root = parse(inputSchemaJson) ?: return emptyMap()
        val props = root.optJSONObject("properties") ?: return emptyMap()
        val out = LinkedHashMap<String, Schema>()
        props.keys().forEach { key ->
            out[key] = build(props.optJSONObject(key) ?: JSONObject().put("type", "string"))
        }
        return out
    }

    /** Nombres que el modelo puede omitir (los que no están en `required`). */
    fun optionalNames(inputSchemaJson: String): List<String> {
        val root = parse(inputSchemaJson) ?: return emptyList()
        val props = root.optJSONObject("properties") ?: return emptyList()
        val required = root.optJSONArray("required")
        val requiredNames = if (required == null) {
            emptySet()
        } else {
            (0 until required.length()).mapNotNull { required.optString(it).takeIf { s -> s.isNotBlank() } }.toSet()
        }
        return props.keys().asSequence().filter { it !in requiredNames }.toList()
    }

    private fun parse(json: String): JSONObject? {
        if (json.isBlank()) return null
        return runCatching { JSONObject(json) }.getOrNull()
    }

    private fun build(node: JSONObject): Schema {
        val description = node.optString("description").trim().take(400).ifBlank { null }
        return when (node.optString("type", "string").lowercase()) {
            "object" -> {
                val props = node.optJSONObject("properties")
                val children = LinkedHashMap<String, Schema>()
                if (props != null) {
                    props.keys().forEach { key ->
                        children[key] = build(props.optJSONObject(key) ?: JSONObject().put("type", "string"))
                    }
                }
                val requiredArr = node.optJSONArray("required")
                val required = if (requiredArr == null) {
                    emptyList()
                } else {
                    (0 until requiredArr.length()).mapNotNull { requiredArr.optString(it).takeIf { s -> s.isNotBlank() } }
                }
                Schema.obj(children, required, description)
            }

            "array" -> Schema.array(
                build(node.optJSONObject("items") ?: JSONObject().put("type", "string")),
                description,
            )

            "integer" -> Schema.integer(description)
            "number" -> Schema.float(description)
            "boolean" -> Schema.boolean(description)
            else -> Schema.string(description)
        }
    }
}
