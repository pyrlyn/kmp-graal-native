package fixture;

import fixture.optional.Gate;

/** The same application with its optional feature linked in. */
public final class MainWithOptional {
    private MainWithOptional() {}

    public static void main(String[] args) throws Exception {
        Main.main(args);
        System.out.println("optional: " + Gate.load("optionalExtra"));
    }
}
