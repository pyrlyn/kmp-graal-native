package accessArguments

import dev.pyrlyn.kmpgraal.access.AccessFactory

class Thing

// The root package has the name of a parameter of the generated functions.
@AccessFactory
fun thing(): Thing = Thing()
