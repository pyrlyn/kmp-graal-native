package example;

import dev.pyrlyn.kmpgraal.ComposeNativeImageFeature;
import dev.pyrlyn.kmpgraal.RegistrationPolicy;

/** App-owned registration: not bundled in the reusable library. */
public final class AppFeature extends ComposeNativeImageFeature {
    public AppFeature() {
        super(RegistrationPolicy.defaults().withApplicationPackage("example"));
    }
}
