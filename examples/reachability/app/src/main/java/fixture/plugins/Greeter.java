package fixture.plugins;

public class Greeter {
    public String greeting = "Hello";

    public String run(String name) { return greeting + ", " + name + "!"; }

    // Overloads that nothing calls: an exact contract must not keep them alive.
    public String run(int times) { return Unused.repeat(greeting, times); }

    public String run(String name, int times) { return Unused.repeat(run(name), times); }
}
