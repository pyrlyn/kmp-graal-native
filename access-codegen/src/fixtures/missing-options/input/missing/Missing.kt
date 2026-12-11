package missing

import dev.pyrlyn.kmpgraal.access.KeepReflection
import dev.pyrlyn.kmpgraal.access.StaticAccess

@StaticAccess
class NeedsRegistryOption

@KeepReflection(rationale = "needs a metadata location")
class NeedsMetadataOptions
