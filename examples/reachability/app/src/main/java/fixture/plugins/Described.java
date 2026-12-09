package fixture.plugins;

/** Only listed, never invoked. */
public class Described {
    public String alpha() { return Unused.format("%08.3f", Math.PI); }

    public String beta(int value) { return Unused.repeat("b", value); }
}
