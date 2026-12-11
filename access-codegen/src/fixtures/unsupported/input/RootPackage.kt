import dev.pyrlyn.kmpgraal.access.AccessFactory
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class RootPackageClass

@AccessFactory
fun rootPackageFactory(): Int = 1
