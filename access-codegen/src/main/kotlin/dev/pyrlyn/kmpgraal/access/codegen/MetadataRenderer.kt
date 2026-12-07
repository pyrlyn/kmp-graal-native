package dev.pyrlyn.kmpgraal.access.codegen

/** `@KeepReflection` rules to exact reachability metadata and its provenance sidecar. */
internal object MetadataRenderer {
    /** One entry per type; only the members a rule names, never an `allDeclared*` switch. */
    fun reachabilityMetadata(rules: List<KeepRule>): String = buildString {
        appendLine("{")
        appendLine("  \"reflection\": [")
        val byType = rules.groupBy { it.type }.toSortedMap()
        byType.entries.forEachIndexed { typeIndex, (type, typeRules) ->
            val methods = typeRules.filter { it.access == KeepAccess.INVOKE }
                .map { it.member!! to it.parameterTypes!! }.distinct()
                .sortedWith(compareBy({ it.first }, { it.second.joinToString(",") }))
            val fields = typeRules.filter { it.access == KeepAccess.FIELD }.map { it.member!! }.distinct().sorted()
            appendLine("    {")
            append("      \"type\": ${jsonString(type)}")
            if (methods.isNotEmpty()) {
                appendLine(",")
                appendLine("      \"methods\": [")
                methods.forEachIndexed { index, (name, parameterTypes) ->
                    append("        { \"name\": ${jsonString(name)}, \"parameterTypes\": [")
                    append(parameterTypes.joinToString(", ", transform = ::jsonString))
                    appendLine("] }" + if (index == methods.lastIndex) "" else ",")
                }
                append("      ]")
            }
            if (fields.isNotEmpty()) {
                appendLine(",")
                appendLine("      \"fields\": [")
                fields.forEachIndexed { index, name ->
                    appendLine("        { \"name\": ${jsonString(name)} }" + if (index == fields.lastIndex) "" else ",")
                }
                append("      ]")
            }
            appendLine()
            appendLine("    }" + if (typeIndex == byType.size - 1) "" else ",")
        }
        appendLine("  ]")
        appendLine("}")
    }

    /** Why each entry exists and which source file asked for it; file names only, no paths. */
    fun provenance(rules: List<KeepRule>): String = buildString {
        appendLine("{")
        appendLine("  \"schema\": 1,")
        appendLine("  \"owner\": \"generated\",")
        appendLine("  \"generator\": ${jsonString("access-codegen $GENERATOR_SCHEMA_VERSION")},")
        appendLine("  \"rules\": [")
        rules.forEachIndexed { index, rule ->
            val member = when (rule.access) {
                KeepAccess.TYPE -> "null"
                KeepAccess.INVOKE -> jsonString(rule.member + rule.parameterTypes!!.joinToString(",", "(", ")"))
                KeepAccess.FIELD -> jsonString(rule.member!!)
            }
            appendLine("    {")
            appendLine("      \"type\": ${jsonString(rule.type)},")
            appendLine("      \"member\": $member,")
            appendLine("      \"access\": ${jsonString(rule.access.json)},")
            appendLine("      \"rationale\": ${jsonString(rule.rationale)},")
            appendLine("      \"source\": ${jsonString(rule.file.fileName)}")
            appendLine("    }" + if (index == rules.lastIndex) "" else ",")
        }
        appendLine("  ]")
        appendLine("}")
    }
}
