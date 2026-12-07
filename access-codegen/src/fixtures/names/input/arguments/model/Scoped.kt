package arguments.model

import dev.pyrlyn.kmpgraal.access.StaticAccess

// Root packages named like what an adapter declares for itself: generated code refers to each of
// them in expression position (a constructor call, a class constant, an object, a factory call).

@StaticAccess
class Scoped(val constructor: constructors.Part, val property: properties.Part = properties.Part("default")) {
    var parameter: parameters.Part? = null

    fun join(function: functions.Part, receiver: receiver.Part, value: value.Part, key: key.Part): String =
        listOf(constructor.name, property.name, function.name, receiver.name, value.name, key.name).joinToString("+")
}

// A class name that is no plain identifier, and with it the name of its adapter object.
@StaticAccess
class `scoped-dto`(val id: Int)
