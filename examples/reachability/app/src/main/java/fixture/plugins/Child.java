package fixture.plugins;

public class Child extends Parent {
    public String own() { return Unused.format("%s", this); }
}
