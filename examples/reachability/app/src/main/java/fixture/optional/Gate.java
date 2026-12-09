package fixture.optional;

/** The only code that reaches the optional plugin; an image without it needs none of that plugin. */
public final class Gate {
    private Gate() {}

    public static Object load(String option) throws Exception {
        Class<?> type = Class.forName("fixture.plugins." + Character.toUpperCase(option.charAt(0)) + option.substring(1));
        Object extra = type.getDeclaredConstructor().newInstance();
        return type.getMethod("describe").invoke(extra);
    }
}
