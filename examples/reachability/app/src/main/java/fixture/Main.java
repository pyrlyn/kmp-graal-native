package fixture;

import fixture.spi.Codec;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;

/**
 * Every access below goes through a name computed at run time, so Native Image cannot fold it
 * and the registration really has to exist.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        // Dynamic class loading from a known set of options.
        for (String option : args.length == 0 ? new String[] {"greeter", "counter"} : args) {
            Object plugin = load(option).getDeclaredConstructor().newInstance();
            Method run = plugin.getClass().getMethod("run", String.class);
            System.out.println(option + ": " + run.invoke(plugin, "fixture"));
        }
        // Field access.
        Class<?> greeter = load("greeter");
        var greeting = greeter.getDeclaredField("greeting");
        System.out.println("field: " + greeting.get(greeter.getDeclaredConstructor().newInstance()));
        // Member query without invocation.
        String[] names = Arrays.stream(load("described").getDeclaredMethods()).map(Method::getName).sorted().toArray(String[]::new);
        System.out.println("query: " + String.join(",", names));
        // A method inherited from a superclass, looked up through the subclass.
        Object child = load("child").getDeclaredConstructor().newInstance();
        System.out.println("inherited: " + child.getClass().getMethod("inherited").invoke(child));
        // Metadata the application wrote itself, outside the contract's package.
        Object user = Class.forName(name("fixture.user", "userConfigured")).getDeclaredConstructor().newInstance();
        System.out.println("user: " + user.getClass().getMethod("value").invoke(user));
        // A service provider inside the package the contract replaces, found the usual way.
        for (Codec codec : ServiceLoader.load(Codec.class)) {
            System.out.println("service: " + codec.encode("fixture"));
        }
        // A jar entry requested by a computed name; the jar has a second entry nothing asks for.
        System.out.println("asset: " + read("files/" + computed("used")));
        // Two jars have this path: the image has to answer like the class path, the first one wins.
        System.out.println("shared: " + read("files/" + computed("shared")));
        // Localized text: the region falls back to the language, an unknown language to the default.
        for (String tag : new String[] {"de-AT", "ja"}) {
            System.out.println("greeting " + tag + ": " + read(directory(Locale.forLanguageTag(tag)) + "/greeting.txt"));
        }
    }

    /** The translations that exist, as generated resource accessors list them: nothing absent is requested. */
    private static String directory(Locale locale) {
        return List.of("de", "pl").contains(locale.getLanguage()) ? "values-" + locale.getLanguage() : "values";
    }

    private static String computed(String file) {
        return name("", file).substring(1).toLowerCase(Locale.ROOT) + ".txt";
    }

    private static String read(String path) throws java.io.IOException {
        String asset = "/composeResources/fixture.assets/" + path;
        try (var in = Main.class.getResourceAsStream(asset)) {
            if (in == null) throw new IllegalStateException("resource " + asset + " is not in the image");
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        }
    }

    static Class<?> load(String option) throws ClassNotFoundException {
        return Class.forName(name("fixture.plugins", option));
    }

    static String name(String packageName, String option) {
        return packageName + "." + Character.toUpperCase(option.charAt(0)) + option.substring(1);
    }
}
