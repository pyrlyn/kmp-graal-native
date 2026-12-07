package fixture.plugins;

import fixture.spi.Codec;

// Not in the contract on purpose: Native Image registers service providers itself, and an exact
// contract for this package must not take that registration away.
public final class ReverseCodec implements Codec {
    @Override
    public String encode(String text) {
        return new StringBuilder(text).reverse().toString();
    }
}
