package fixture.plugins;

public class Parent {
    public String inherited() { return "from " + getClass().getSimpleName() + " via Parent"; }
}
