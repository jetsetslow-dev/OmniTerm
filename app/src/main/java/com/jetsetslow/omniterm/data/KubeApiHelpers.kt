package com.jetsetslow.omniterm.data

/**
 * The label selector a workload's pod selector names: its matchLabels entries, then each
 * matchExpressions term (`key in (a,b)`, `key notin (…)`, `key`, `!key`). Empty when it names none.
 */
internal fun kubeLabelSelector(selector: Any?): String {
    val map = selector as? Map<*, *> ?: return ""
    val parts = mutableListOf<String>()
    (map["matchLabels"] as? Map<*, *>)?.entries?.forEach { (key, value) -> if (key != null) parts += "$key=$value" }
    (map["matchExpressions"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { expression ->
        val key = expression["key"]?.toString()?.takeIf { it.isNotBlank() } ?: return@forEach
        val values = (expression["values"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
        when (expression["operator"]?.toString()) {
            "In" -> if (values.isNotEmpty()) parts += "$key in (${values.joinToString(",")})"
            "NotIn" -> if (values.isNotEmpty()) parts += "$key notin (${values.joinToString(",")})"
            "Exists" -> parts += key
            "DoesNotExist" -> parts += "!$key"
        }
    }
    return parts.joinToString(",")
}
