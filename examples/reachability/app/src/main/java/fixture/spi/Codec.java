package fixture.spi;

/** Service whose only provider lives in the package the fixture contract replaces. */
public interface Codec {
    String encode(String text);
}
