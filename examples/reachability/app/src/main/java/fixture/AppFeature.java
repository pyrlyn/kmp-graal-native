package fixture;

import dev.pyrlyn.kmpgraal.ComposeNativeImageFeature;
import dev.pyrlyn.kmpgraal.RegistrationPolicy;

/** The compatible baseline: every declared member of the plugin package is invocable. */
public final class AppFeature extends ComposeNativeImageFeature {
    public AppFeature() {
        super(RegistrationPolicy.defaults().withApplicationPackage("fixture.plugins"));
    }
}
