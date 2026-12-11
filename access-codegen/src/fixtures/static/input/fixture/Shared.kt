package fixture

// Nothing in this file is annotated. The adapter of Dial, declared in Dependents.kt, depends on
// both declarations, which is what the incremental test edits.

typealias Label = String

interface Gauge {
    val level: Int
}
