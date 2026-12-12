package zombie.fixture;

/**
 * Same-package fixture declaring a method with the same signature as the target's private
 * {@code hidden()}. Compiles (it is not an override), but resolution must reject it.
 */
public class PrivateOverrideHooks extends FaithfulTarget {
    public void hidden() {}
}
