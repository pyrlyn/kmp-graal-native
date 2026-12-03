package kmpgraal;

import dev.pyrlyn.kmpgraal.ComposeNativeImageFeature;
import dev.pyrlyn.kmpgraal.RegistrationPolicy;

/** Sample adapter: application registration and tracing metadata stay with this sample. */
public final class KmpComposeFeature extends ComposeNativeImageFeature {
    public KmpComposeFeature() {
        super(RegistrationPolicy.defaults()
            .withApplicationJarStem("desktopApp")
            .withApplicationJarStem("shared")
            .withApplicationPackage("kmpgraal"));
    }
}
