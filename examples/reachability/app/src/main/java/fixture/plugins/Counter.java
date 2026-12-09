package fixture.plugins;

public class Counter {
    public String run(String name) { return name.length() + " characters"; }

    public String run(Object ignored) { return Unused.format("%s", ignored); }
}
