package zombie.fixture;

/** Target for faithful override-hook tests: subclassed by fixture hook classes 1:1. */
public class FaithfulTarget {
    public int calls;
    protected int shield;
    private int vault;
    public static int staticCalls;

    public void render() {
        calls++;
        hidden();
    }

    public void render(int amount) {
        if (amount > 0) {
            calls += amount;
        } else {
            calls += 100;
        }
    }

    public int value() {
        return calls;
    }

    public static void statik(int amount) {
        staticCalls += amount;
    }

    protected int prot() {
        return shield;
    }

    public int vaultValue() {
        return vault;
    }

    private void hidden() {
        vault++;
    }
}
