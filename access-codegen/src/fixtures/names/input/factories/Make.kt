package factories

import dev.pyrlyn.kmpgraal.access.AccessFactory

@AccessFactory
fun make(name: String = "made"): constructors.Part = constructors.Part(name)
